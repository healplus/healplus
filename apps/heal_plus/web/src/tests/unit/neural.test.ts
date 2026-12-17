import {it,expect,vi} from 'vitest';
import {readAnalysis,analyzeImage} from '../../services/heal-analyzer/neuralStream';
vi.mock('../../lib/getAccessToken',()=>({getAccessToken:vi.fn()}));
const stream=(...frames:object[])=>new ReadableStream<Uint8Array>({start(c){for(const frame of frames)c.enqueue(new TextEncoder().encode(JSON.stringify(frame)+'\n'));c.close()}});
const img={stage:'image',width:200,height:100};
const roi={stage:'roi',score:.72,pixels:100,mask:'iVBORw0KGgoAAAAB'};
const tissue={stage:'tissue',counts:[10,0,20,30,35,5],mask:roi.mask};
const result={stage:'result',review:true,elapsed_ms:310,low_signal:false,versions:{roi:'a'.repeat(64),tissue:'b'.repeat(64)}};
it('reconstrói as etapas na ordem da inferência',async()=>{
 const cb=vi.fn();
 await readAnalysis(stream(img,roi,tissue,result),cb);
 expect(cb).toHaveBeenCalledTimes(4);
 expect(cb.mock.calls[1][0]).toEqual({image:img,roi});
});
it('recusa fluxo fora de ordem, parcial ou com contagens incorretas',async()=>{
 for(const frames of [[roi],[img,roi],[img,roi,{...tissue,counts:[1,2,3,4,5,6]},result]]){
  await expect(readAnalysis(stream(...frames),vi.fn())).rejects.toThrow();
 }
});
it('permite uma abstenção sem inventar tecidos',async()=>{
 await readAnalysis(stream(img,{...roi,pixels:0},{stage:'abstain',reason:'area'}),vi.fn());
});
it('exige consentimento antes do envio',async()=>{
 await expect(analyzeImage(new Blob(),false,new AbortController().signal,vi.fn())).rejects.toThrow('Confirme');
});
