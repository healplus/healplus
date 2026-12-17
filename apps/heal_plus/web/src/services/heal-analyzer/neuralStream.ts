import { z } from 'zod';
import { getAccessToken } from '../../lib/getAccessToken';

const mask = z.string().max(6000000).regex(/^iVBORw0KGgo[A-Za-z0-9+/]+=*$/);
const hash = z.string().regex(/^[a-f0-9]{64}$/);
const size = z.int().min(1).max(1024);
const event = z.discriminatedUnion('stage', [
  z.object({stage:z.literal('image'),width:size,height:size}),
  z.object({stage:z.literal('roi'),mask,pixels:z.int().nonnegative(),score:z.number().min(0).max(1)}),
  z.object({stage:z.literal('tissue'),mask,counts:z.array(z.int().nonnegative()).length(6)}),
  z.object({stage:z.literal('result'),low_signal:z.boolean(),review:z.literal(true),elapsed_ms:z.int().nonnegative(),versions:z.object({roi:hash,tissue:hash})}),
  z.object({stage:z.literal('abstain'),reason:z.literal('area')})
]);
type Frame = z.infer<typeof event>;
export type Analysis = { [K in Frame['stage']]?: Extract<Frame,{stage:K}> };

export async function readAnalysis(stream:ReadableStream<Uint8Array>, update:(next:Analysis)=>void) {
  const reader=stream.getReader();
  const decoder=new TextDecoder();
  const state:Analysis={};
  let buffer='';
  try {
    while(true){
      const {value,done}=await reader.read();
      if(done)break;
      buffer+=decoder.decode(value,{stream:true});
      const lines=buffer.split('\n');
      buffer=lines.pop()!;
      if(buffer.length>6100000)throw Error();
      for(const line of lines){
        const item=event.parse(JSON.parse(line));
        if(state[item.stage] || state.abstain || state.result)throw Error();
        switch(item.stage){
          case 'image':state.image=item;break;
          case 'roi':
            if(!state.image || item.pixels>state.image.width*state.image.height)throw Error();
            state.roi=item;break;
          case 'tissue':
            if(!state.roi?.pixels || item.counts.reduce((a,b)=>a+b,0)!==state.roi.pixels)throw Error();
            state.tissue=item;break;
          case 'result':
            if(!state.tissue)throw Error();
            state.result=item;break;
          case 'abstain':
            if(!state.roi || state.tissue)throw Error();
            state.abstain=item;break;
        }
        update({...state});
      }
    }
    if(buffer.trim() || !(state.result || state.abstain))throw Error();
  }finally{await reader.cancel().catch(()=>undefined)}
}

export class NeuralError extends Error {}
export async function analyzeImage(file:Blob, consent:boolean, signal:AbortSignal, update:(next:Analysis)=>void) {
  if(!consent)throw new NeuralError('Confirme o uso de uma imagem sintética.');
  const token=await getAccessToken();
  const response=await fetch('/api/clinical/neural-analysis',{method:'POST',signal,body:file,
    headers:{Authorization:'Bearer '+token,'X-Research-Consent':'true','Content-Type':file.type},
    redirect:'error',cache:'no-store'});
  if(!response.ok || !response.body){
    const messages:Record<number,string>={
      401:'Sessão expirada. Entre novamente.',
      403:'Acesso negado. Confira sua sessão e a autorização de envio.',
      413:'Escolha uma imagem de até 10 MB.',
      415:'Escolha uma imagem JPG, PNG ou WebP.',
      422:'Não foi possível ler a imagem. Use uma imagem estática de até 12 MP, com lados entre 64 e 8.192 pixels.',
      429:'Servidor ocupado. Aguarde e tente novamente.'
    };
    throw new NeuralError(messages[response.status] || 'Serviço de análise indisponível. Tente novamente em instantes.');
  }
  await readAnalysis(response.body,update);
}
