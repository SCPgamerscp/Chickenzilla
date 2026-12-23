"""Regenerate the 10-second pre-beam sequence from the supplied MP4 using FFmpeg."""
import sys
import subprocess as sp
from pathlib import Path
src = Path(sys.argv[1]).resolve()
assets = Path('src/main/resources/assets/chickenzilla')
assert (assets/'sounds.json').exists(), 'Run from the Gradle project root.'
target = assets/'movie/charge'
target.mkdir(exist_ok=True, parents=True)
def ff(*args):
    sp.run(['ffmpeg','-nostdin','-hide_banner','-loglevel','error','-y','-i',str(src),*args],check=True)
ff('-map','0:v:0','-an','-vf','fps=24,scale=1280:720:out_range=full,format=yuvj420p','-frames:v','240','-c:v','mjpeg','-q:v','3','-huffman','optimal','-start_number','0',str(target/'%04d.jpg'))
ff('-map','0:a:0','-vn','-af','atrim=duration=10,afade=t=in:d=0.01,afade=t=out:st=9.96:d=0.04','-ar','48000','-ac','2','-c:a','libvorbis','-q:a','6',str(assets/'sounds/cutin.ogg'))
assert all((target/f'{i:04d}.jpg').is_file() for i in range(240))
