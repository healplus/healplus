import io
import unittest
import numpy as np
from PIL import Image, ImageDraw
from inference import process,decode

def sample():
    image = Image.new("RGB",(512,384),(207,149,115))
    draw = ImageDraw.Draw(image)
    for r,c in [(98,"#b76053"),(89,"#f7a097"),(81,"#9e3028"),(52,"#a33a37"),(23,"#e8be65")]:
        draw.ellipse((255-r,191-r*.82,255+r,191+r*.82), fill=c)
    noise = np.random.default_rng(7).normal(0,8,(384,512,1))
    return Image.fromarray(np.clip(np.asarray(image)+noise,0,255).astype(np.uint8))

class TestInference(unittest.TestCase):
    def test_networks(self):
        events=[]
        process(sample(),lambda **e:events.append(e))
        print([(e['stage'],e.get('pixels'),e.get('score'),e.get('counts')) for e in events])
        self.assertEqual([x['stage'] for x in events],['image','roi','tissue','result'])
        self.assertEqual(sum(events[2]['counts']),events[1]['pixels'])
        self.assertNotEqual(events[2]['mask'],events[1]['mask'])
        self.assertTrue(events[3]['review'])
    def test_invalid(self):
        data=io.BytesIO()
        Image.new('RGB',(40,40)).save(data,format='PNG')
        for raw,fmt in [(data.getvalue(),'image/png'), (b'junk','image/webp'), (data.getvalue(),'image/jpeg')]:
            with self.assertRaises((ValueError,OSError)):
                decode(raw,fmt)

if __name__=='__main__':
    unittest.main()
