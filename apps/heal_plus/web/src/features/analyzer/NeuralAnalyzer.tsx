import {useEffect,useRef,useState} from 'react';
import {Link} from 'react-router';
import {ImagePlus, PanelLeft, ScanLine, X, Check, LoaderCircle} from 'lucide-react';
import {useAuth} from '../../app/providers/AuthProvider';
import {analyzeImage,NeuralError,type Analysis} from '../../services/heal-analyzer/neuralStream';
import './neural.css';

const classes=[
  ['Fundo na região','#6c7585'],['Indeterminado','#917dba'],['Granulação','#e2465d'],
  ['Esfacelo','#ecac13'],['Necrose','#382a25'],['Epitelização','#1fa69e']
];
const percent=(n:number)=>n.toLocaleString('pt-BR',{style:'percent',maximumFractionDigits:2});
type Layer='original'|'roi'|'tissue';
const layers: [Layer,string][]=[['original','Original'],['roi','Ferida'],['tissue','Tecidos']];

export function NeuralAnalyzer({toggle}:{toggle:()=>void}){
  const {user}=useAuth();
  return <SessionAnalysis key={user?.uid} toggle={toggle}/>;
}

function SessionAnalysis({toggle}:{toggle:()=>void}){
  const input=useRef<HTMLInputElement>(null);
  const active=useRef<AbortController | null>(null);
  const [source,setSource]=useState<{file:Blob,url:string,sample:boolean}>();
  const [state,setState]=useState<Analysis>({});
  const [consent,setConsent]=useState(false);
  const [busy,setBusy]=useState(false);
  const [loading,setLoading]=useState(false);
  const [error,setError]=useState('');
  const [layer,setLayer]=useState<Layer>('original');
  const [opacity,setOpacity]=useState(85);
  const {image,roi,tissue,result,abstain}=state;
  useEffect(()=>()=>{if(source)URL.revokeObjectURL(source.url)},[source]);
  useEffect(()=>()=>active.current?.abort(),[]);
  function reset(){
    active.current?.abort();active.current=null;
    setBusy(false);setLoading(false);setState({});setLayer('original');setError('');
    setConsent(false);setSource(undefined);setOpacity(85);
  }
  async function choose(file?:File){
    reset();
    const controller=new AbortController();
    active.current=controller;
    setLoading(true);
    try{
      const blob=file || await fetch('/synthetic-segmentation.png',{signal:controller.signal}).then(r=>r.blob());
      if(!blob || !['image/jpeg','image/webp','image/png'].includes(blob.type)||!blob.size||blob.size>10485760)
        throw new NeuralError('Use uma imagem JPG, PNG ou WebP de até 10 MB.');
      const bitmap=await createImageBitmap(blob);
      const {width,height}=bitmap;
      bitmap.close();
      if(width*height>12000000 || Math.max(width,height)>8192 || Math.min(width,height)<64)
        throw new NeuralError('Use até 12 MP, com lados entre 64 e 8.192 pixels.');
      if(!controller.signal.aborted)setSource({file:blob,url:URL.createObjectURL(blob),sample:!file});
    }catch(e){if(!controller.signal.aborted)setError(e instanceof NeuralError?e.message:'Imagem inválida. Selecione outro arquivo.')}
    finally{if(!controller.signal.aborted)setLoading(false)}
  }
  async function run(){
    if(!source || !consent || busy)return;
    const ctrl=new AbortController();
    active.current=ctrl;
    setState({});setBusy(true);setError('');setLayer('original');
    try{
      await analyzeImage(source.file,consent,ctrl.signal,next=>{
        if(ctrl.signal.aborted)return;
        setState(next);
        setLayer(next.tissue?'tissue':next.roi?'roi':'original');
      });
    }catch(e){
      if(!ctrl.signal.aborted){
        setError(e instanceof NeuralError?e.message:'Análise interrompida. Verifique a conexão e tente novamente.');
        setState({});setLayer('original');
      }
    }finally{if(!ctrl.signal.aborted)setBusy(false)}
  }
  const overlay=layer==='original'?null:state[layer]?.mask;
  const steps=['Verificar imagem','Delimitar ferida','Mapear tecidos','Reunir resultados'];
  const completed=[image,roi,tissue,result].filter(Boolean).length;
  const done=!!result&&!busy;
  return <main className="neural">
    <header><button className="collapse-rail" onClick={toggle} aria-label="Alternar barra lateral"><PanelLeft size={20}/></button>
      <h1>Heal Analyzer</h1><Link to="/analyzer?mode=manual">Editor de ROI</Link></header>
    <div className="neural-layout">
      <section aria-label="Imagem e máscaras">
        {!source?<div className="image-source" onDragOver={e=>e.preventDefault()} onDrop={e=>{e.preventDefault();if(e.dataTransfer.files[0])void choose(e.dataTransfer.files[0])}}>
          <ImagePlus size={40} strokeWidth={1.5}/>
          <h2>Selecione uma imagem</h2>
          <p>JPG, PNG ou WebP · Até 10 MB e 12 MP</p>
          <button className="primary" disabled={loading} onClick={()=>input.current?.click()}>{loading?'Verificando…':'Escolher arquivo'}</button>
          <button disabled={loading} onClick={()=>void choose()}>Usar exemplo sintético</button>
        </div>:<>
          <div className="layers">{layers.map(([key,label])=><button key={key} aria-pressed={key===layer} disabled={key!=='original'&&!state[key]} onClick={()=>setLayer(key)}>{label}</button>)}
          <button aria-label="Remover imagem e limpar análise" onClick={reset}><X size={19}/></button></div>
          <div className="scan-frame"><img alt={source.sample?'Exemplo sintético':'Imagem selecionada'} src={source.url}/>
            {overlay&&<img className="overlay" alt={layer==='roi'?'Máscara da ferida':'Mapa de tecidos'} src={'data:image/png;base64,'+overlay} style={{opacity:opacity/100}}/>}
          </div>
          {overlay&&<label className="opacity">Opacidade<input type="range" min="0" max="100" value={opacity} onChange={e=>setOpacity(+e.target.value)}/>{opacity}%</label>}
        </>}
        <input ref={input} type="file" hidden accept="image/jpeg,image/png,image/webp" onChange={e=>{const f=e.currentTarget.files?.[0];e.currentTarget.value='';if(f)void choose(f)}}/>
      </section>
      <section className="analysis-info">
        <h2>{done?'Resultado experimental':abstain?'Região inconclusiva':'Análise por etapas'}</h2>
        {!done && !abstain && <ol>{steps.map((step,i)=><li key={step} data-active={busy&&i===completed} data-done={i<completed}>
          <span>{i<completed?<Check size={15}/>:busy&&i===completed?<LoaderCircle className="animate-spin motion-reduce:animate-none" size={16}/>:i+1}</span>{step}</li>)}</ol>}
        <div role="status">{busy?(steps[completed]||'Finalizando')+'…':done?'Análise concluída':null}</div>
        {error&&<p role="alert">{error}</p>}
        {abstain&&<p>A máscara ficou vazia, muito pequena ou extensa demais. Tente outra imagem para avaliar os tecidos.</p>}
        {done&&tissue&&roi&&image&&result&&<>
          <p>A região delimitada ocupa <strong>{percent(roi.pixels/(image.width*image.height))}</strong> da imagem. Distribuição dos pixels nessa região</p>
          {result.low_signal&&<p role="alert">Sinal fraco na delimitação. Considere o mapa inconclusivo.</p>}
          <ul>{classes.map(([name,color],i)=>({name,color,count:tissue.counts[i]})).sort((a,b)=>b.count-a.count).map(({name,color,count})=>
            <li key={name}><i style={{background:color}}/>{name}<strong>{percent(count/roi.pixels)}</strong></li>)}</ul>
          <details><summary>Dados da inferência</summary>
            <p>Imagem processada em {image.width} × {image.height} px · {result.elapsed_ms} ms</p>
            <p>Ferida · LR-ASPP · {roi.pixels.toLocaleString('pt-BR')} px · limiar 0,30<br/>SHA-256 <code>{result.versions.roi}</code></p>
            <p>Tecidos · U-Net · seis classes<br/>SHA-256 <code>{result.versions.tissue}</code></p>
          </details>
        </>}
        <p className="limitations">Somente para testes com imagens sintéticas. A rede de feridas ficou abaixo da meta de validação e a de tecidos usou rótulos automáticos. Sem validade diagnóstica.</p>
        {source&&!done&&!abstain&&<>
          <label className="permission"><input type="checkbox" checked={consent} disabled={busy} onChange={e=>setConsent(e.target.checked)}/>Confirmo que a imagem é sintética e autorizo o processamento local, sem salvar no prontuário.</label>
          {busy?<button onClick={reset}>Cancelar análise</button>:<button className="primary" disabled={!consent} onClick={()=>void run()}><ScanLine size={18}/>Iniciar análise</button>}
        </>}
        {(done||abstain)&&<button className="primary" onClick={reset}>Nova análise</button>}
      </section>
    </div>
  </main>
}
