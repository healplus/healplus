"""Build the two CPU graphs from the selected local research checkpoints."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import sys
import torch
from torchvision.models.segmentation import lraspp_mobilenet_v3_large

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--roi', type=Path, required=True)
parser.add_argument('--tissue', type=Path, required=True)
parser.add_argument('--architecture-root', type=Path, required=True)
args = parser.parse_args()
sys.path.insert(0, str(args.architecture_root.resolve()))
from neural.models import build_model

base = Path(__file__).parent
torch.set_num_threads(2)
torch.manual_seed(10)

def load(path, expected):
    content = path.read_bytes()
    if hashlib.sha256(content).hexdigest() != expected:
        raise ValueError("Unexpected checkpoint")
    return torch.load(io.BytesIO(content), map_location="cpu", weights_only=True)

class Wound(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, x):
        return self.model(x)["out"]

def export(model, name, size):
    model.eval()
    image = torch.rand(1, 3, size, size)
    graph = torch.jit.trace(model, image)
    path = base / (name + '.ts')
    graph.save(str(path))
    other = torch.rand_like(image)
    torch.testing.assert_close(torch.jit.load(str(path))(other), model(other))
    return hashlib.sha256(path.read_bytes()).hexdigest()

roi = load(args.roi,
           '03d836b85ab9d5d7ca9b7ed9c0290d5136ea333a045e2615517568fc07645ff2')
proposal = load(args.tissue,
                '6fa4b8df8b85ebdda27bcfbd1c8309bdfe9df50698d849deb054f94d5366ea77')
cfg = proposal['config']
assert cfg['classes'] == ['background','wound_uncertain','granulation','slough','necrosis','epithelialization']
assert roi['training_args']['image_size'] == 256 and cfg['image_size'] == 128
assert roi['decision_threshold'] == 0.3
print(roi['clinical_status'], roi['license_scope'], len(proposal['history']))
model = lraspp_mobilenet_v3_large(weights=None, weights_backbone=None, num_classes=1)
model.load_state_dict(roi['model_state_dict'])
tissue = build_model(cfg['model'], out_channels=cfg['num_classes'], base=cfg['base'])
tissue.load_state_dict(proposal['state_dict'])
with torch.no_grad():
    hashes = {'roi': export(Wound(model),'roi',256), 'tissue': export(tissue,'tissue',128)}
(base / 'hashes.json').write_text(json.dumps(hashes), encoding='ascii')
print('Both graphs match PyTorch')
