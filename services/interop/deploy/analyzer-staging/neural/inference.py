"""Ephemeral research inference. Only the staging gateway can reach this loopback."""
import base64
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
import os
from pathlib import Path
import time

import cv2
import numpy as np
from PIL import Image, ImageOps
import torch

torch.set_num_threads(2)
cv2.setNumThreads(1)
ROOT = Path(__file__).resolve().parent
HASHES = json.loads((ROOT / "hashes.json").read_text())
FORMATS = {"image/jpeg": "JPEG", "image/png": "PNG", "image/webp": "WEBP"}
COLORS = [(108,117,133), (145,125,186), (226,70,93), (236,172,19), (56,42,37), (31,166,158)]
LIMIT = 10 * 1024 * 1024

def load(name):
    graph = (ROOT / (name + ".ts")).read_bytes()
    if hashlib.sha256(graph).hexdigest() != HASHES[name]:
        raise RuntimeError("Unverified graph")
    return torch.jit.load(io.BytesIO(graph), map_location="cpu").eval()

roi, tissue = load("roi"), load("tissue")

def decode(raw, mime):
    with Image.open(io.BytesIO(raw), formats=[FORMATS[mime]]) as source:
        if (source.width * source.height > 12_000_000 or min(source.size) < 64
                or max(source.size) > 8192 or getattr(source, "is_animated", False)):
            raise ValueError("size")
        image = ImageOps.exif_transpose(source).convert("RGB")
        image.thumbnail((1024,1024), Image.Resampling.LANCZOS)
        return image

def tensor(arr):
    return torch.from_numpy(np.ascontiguousarray(arr.transpose(2,0,1))).unsqueeze(0).float()

def segment(image):
    w,h = image.size
    scale = 256 / max(w,h)
    a,b = max(1,round(w*scale)),max(1,round(h*scale))
    x,y = (256-a)//2,(256-b)//2
    tile = Image.new("RGB",(256,256))
    tile.paste(image.resize((a,b),Image.Resampling.BILINEAR),(x,y))
    rgb = np.array(tile,dtype=np.float32)/255
    inp = (rgb-np.array([.485,.456,.406],np.float32))/np.array([.229,.224,.225],np.float32)
    prob = roi(tensor(inp)).sigmoid()[0,0].numpy()
    prob = cv2.resize(prob[y:y+b,x:x+a],(w,h),interpolation=cv2.INTER_LINEAR)
    if not np.isfinite(prob).all():
        raise ValueError("Invalid logits")
    kernel = np.ones((3,3),np.uint8)
    mask = cv2.morphologyEx((prob>=.3).astype(np.uint8),cv2.MORPH_OPEN,kernel)
    mask = cv2.morphologyEx(mask,cv2.MORPH_CLOSE,kernel,iterations=2)
    _,labels,stats,_ = cv2.connectedComponentsWithStats(mask,connectivity=8)
    keep = stats[:,cv2.CC_STAT_AREA] >= max(16,round(mask.size*.0005))
    keep[0] = False
    region = keep[labels]
    score = float(prob[region].mean()) if region.any() else 0.
    return region,score

def classify(image,region):
    small = cv2.resize(np.asarray(image),(128,128),interpolation=cv2.INTER_AREA)
    probs = tissue(tensor(small.astype(np.float32)/255)).softmax(1)[0].numpy()
    if not np.isfinite(probs).all():
        raise ValueError("Invalid logits")
    logits = np.stack([cv2.resize(p,image.size,interpolation=cv2.INTER_LINEAR) for p in probs])
    labels = logits.argmax(axis=0)
    return labels, np.bincount(labels[region],minlength=len(COLORS)).tolist()

def overlay(region,colors):
    data = np.zeros((*region.shape,4),np.uint8)
    data[region,:3] = colors
    data[region,3] = 175
    lines,_ = cv2.findContours(region.astype(np.uint8),cv2.RETR_EXTERNAL,cv2.CHAIN_APPROX_SIMPLE)
    cv2.drawContours(data,lines,-1,(18,153,224,255),max(1,round(max(region.shape)/300)))
    png = io.BytesIO()
    Image.fromarray(data).save(png,format="PNG")
    return base64.b64encode(png.getvalue()).decode("ascii")

def process(image,emit):
    start = time.monotonic()
    with torch.inference_mode():
        emit(stage="image",width=image.width,height=image.height)
        region,score = segment(image)
        pixels = int(region.sum())
        ratio = pixels/region.size
        emit(stage="roi",mask=overlay(region,(80,195,247)),pixels=pixels,score=round(score,5))
        if ratio<.002 or ratio>.95:
            emit(stage="abstain",reason="area")
            return
        # Research preview preserves uncertain classes and never writes clinical records.
        labels,counts = classify(image,region)
        emit(stage="tissue",mask=overlay(region,np.array(COLORS)[labels[region]]),counts=counts)
        emit(stage="result",review=True,low_signal=score<.60,elapsed_ms=round(1000*(time.monotonic()-start)),
             versions=HASHES)

class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def do_POST(self):
        if self.path != "/infer" or self.headers.get("X-Research-Consent") != "true":
            return self.send_error(403)
        mime = self.headers.get("Content-Type")
        if mime not in FORMATS:
            return self.send_error(415)
        try:
            length = int(self.headers.get("Content-Length","0"))
            if not 0 < length <= LIMIT:
                return self.send_error(413)
            self.connection.settimeout(15)
            image = decode(self.rfile.read(length),mime)
        except Exception:
            return self.send_error(422)
        self.send_response(200)
        self.send_header("Content-Type","application/x-ndjson")
        self.end_headers()
        def emit(**event):
            self.wfile.write((json.dumps(event,allow_nan=False)+"\n").encode())
            self.wfile.flush()
        try:
            process(image,emit)
        except (BrokenPipeError, ConnectionResetError):
            return
        except Exception:
            emit(stage="error")

if __name__ == "__main__":
    HTTPServer((os.environ.get("HEAL_INFERENCE_BIND", "127.0.0.1"),5077),Handler).serve_forever()
