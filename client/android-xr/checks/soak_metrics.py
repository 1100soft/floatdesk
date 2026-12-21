#!/usr/bin/env python3
"""Check minute-rate baseline changes and the matrix trend parser."""
from pathlib import Path
import importlib.util
import json
import subprocess
import sys
import tempfile

root=Path(__file__).parents[1]/'app/src/main/java/dev/floatdesk/client'
source=root/'net/SoakMetrics.kt'
code='''package dev.floatdesk.client.net
fun main(){
 val rates=SoakFrameRates()
 check(rates.sample(1000,FrameCounters(1,10,20))==null)
 check(rates.sample(61000,FrameCounters(1,1810,3620))==FrameRates(30.0,60.0))
 check(rates.sample(121000,FrameCounters(1,1810,3620))==FrameRates(0.0,0.0))
 check(rates.sample(181000,FrameCounters(2,5,6))==null)
 check(rates.sample(241000,null)==null)
 check(rates.sample(301000,FrameCounters(3,99,99))==null)
 check(rates.sample(361000,FrameCounters(3,10,10))==null)
}
'''
lib=Path(sys.argv[1]);stdlib=next(lib.glob('kotlin-stdlib-*.jar'))
with tempfile.TemporaryDirectory(prefix='floatdesk-soak-') as tmp:
    p=Path(tmp)/'SoakCheck.kt';p.write_text(code)
    subprocess.run(['java','-Xmx512m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(stdlib),'-d',tmp,str(p),str(source)],check=True)
    subprocess.run(['java','-cp',tmp+':'+str(stdlib),'dev.floatdesk.client.net.SoakCheckKt'],check=True)
    matrix=Path(__file__).parents[3]/'scripts/headset-matrix.py'
    spec=importlib.util.spec_from_file_location('headset_matrix',matrix)
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    baseline={'pid':1,'elapsedMs':1000,'live':2,'retired':0,'imageFps':None}
    updated={**baseline,'elapsedMs':61000,'retired':2,'imageFps':12.5}
    restarted={**baseline,'pid':2}
    log='\n'.join('12-20 22:00:00.000 I Floatdesk: soak_sample '+json.dumps(row) for row in [baseline,baseline,updated,restarted])
    samples=module.soak_samples(log+'\nFloatdesk: soak_sample bad-json')
    assert len(samples)==3 and [row['pid'] for row in samples]==[1,1,2]
    table='\n'.join(module.soak_table(samples))
    assert '12.5' in table and '—' in table and 'Retired' in table
    assert 'No soak samples' in '\n'.join(module.soak_table([]))
print('PASS soak-rate resets, missing data, duplicate suppression and trend summary')
