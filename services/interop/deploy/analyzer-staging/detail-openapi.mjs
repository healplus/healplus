export function describeApi(spec){
 const {paths,components:{schemas}}=spec;
 const text={type:'string'},bool={type:'boolean'},int={type:'integer',minimum:0};
 const object=(properties,required=Object.keys(properties))=>({type:'object',properties,required});
 const array=items=>({type:'array',items});
 const ref=name=>({$ref:'#/components/schemas/'+name});
 const unit={type:'number',minimum:0,maximum:1};
 const positive={type:'number',exclusiveMinimum:0,maximum:1};
 const dim={type:'integer',minimum:1,maximum:20000};
 const example={version:'1.0',tool:'polygon',points:[{x:.23,y:.22},{x:.72,y:.31},{x:.58,y:.74}],bounding_box:{x:.23,y:.22,width:.49,height:.52},confirmed:true,image_width:512,image_height:384};
 schemas.Regiao=object({
   version:{...text,minLength:1,maxLength:40,description:'Versão da marcação.'},
   tool:{...text,enum:['polygon','circle','freehand'],description:'Ferramenta usada para o contorno.'},
   points:{...array(object({x:unit,y:unit})),minItems:3,maxItems:4096,description:'Pelo menos três pontos distintos. Coordenadas normalizadas, origem no canto superior esquerdo.'},
   bounding_box:{...object({x:unit,y:unit,width:positive,height:positive}),description:'Retângulo normalizado. Largura e altura positivas.'},
   area_ratio:{...unit,description:'Fração da imagem coberta pela seleção.'},
   confirmed:{type:'boolean',const:true,default:true,description:'A API recusa regiões não confirmadas.'},
   image_width:{...dim,description:'Largura da imagem enviada em pixels.'},image_height:{...dim,description:'Altura da imagem enviada em pixels.'}
 },['version','tool','points','image_width','image_height']);
 schemas.Regiao.example=example;
 const part=object({status:text,reason_code:text});
 schemas.Capacidades=object({api_version:{...text,example:'1.1.0'},contract_version:text,service:text,resource:text,
   runtime:object({status:text,canonical_engine:text,generative_fallback_allowed:bool,components:object({canonical_analyzer:part,torch:part,transformers:part})}),
   inputs:object({content_type:text,image_field:text,image_formats:array(text),optional_fields:array(text),roi_tools:array(text),multiple_rois:bool}),
   outputs:object({tissue_taxonomy:array(text),visuals:array(text),retrievable:bool,idempotency_key_supported:bool}),
   clinical_use:object({classification:text,clinician_review_required:bool,limitations_disclosed_per_result:bool}),
   evidence_basis:array(object({title:text,url:{...text,format:'uri'},scope:text}))});
 schemas.Problema=object({type:text,title:text,status:int,detail:text,instance:text,code:text,error:text,request_id:text});
 const op=path=>paths[path].post;
 const json=(route)=>op(route).requestBody.content['application/json'].schema;
 paths['/health'].get.description='Pública. Sem corpo ou parâmetros. Verifica se o processo Java responde.';
 op('/auth/logout').description='Revoga as sessões da conta em todos os dispositivos. Requer somente o Bearer da sessão.';
 op('/auth/logout').summary='Encerrar todas as sessões';
 const cap=paths['/wound-analyses/capabilities'].get;
 cap.description='Requer apenas autenticação. Descreve o motor Java, os formatos, os recursos disponíveis e as limitações. A inferência experimental de staging é separada.';
 cap.responses[200].content['application/json'].schema=ref('Capacidades');
 const one=paths['/wound-analyses/{analysisId}'].get;
 one.description='Recupera um resultado persistido que pertence ao usuário autenticado. Não aceita filtros de consulta.';
 Object.assign(one.parameters[0],{description:'UUID do resultado devolvido em Location após a criação.',example:'1b19df50-47f1-473a-a187-df704a5a16fa'});
 for(const path of ['/analyze','/wound-analyses']){
   const a=op(path);
   a.description=(a.deprecated?'Compatibilidade com clientes antigos. Use POST /wound-analyses. ':'')+
   'Motor heurístico Java com persistência no Supabase. Envie uma imagem sintética em multipart/form-data. Sem roi_payload, o motor tenta localizar a região. A sessão determina o proprietário. Não envie parâmetros na URL.';
   const key=a.parameters[0];
   Object.assign(key,{required:false,description:'Chave por operação. Reutilize somente com a mesma imagem e o mesmo contexto. Conteúdo diferente gera 409.',example:'ensaio-2026-001'});
   key.schema.pattern='^[A-Za-z0-9._:-]{8,128}$';
   const form=a.requestBody.content['multipart/form-data'].schema;
   form.additionalProperties=false;
   const p=form.properties;
   p.image.description='Arquivo único, JPEG, PNG ou WebP. Até 10 MiB e 12 MP. Extensão e MIME devem corresponder ao conteúdo.';
   p.patient_id={...p.patient_id,description:'UUID de paciente da conta. Pode ser omitido quando a avaliação identifica o paciente.'};
   p.evaluation_id={...p.evaluation_id,description:'UUID da avaliação da conta. Caso patient_id também seja enviado, os dois devem corresponder.'};
   p.roi_payload={...text,description:'Texto JSON de até 1 MiB. Objeto Regiao ou lista de 1 a 10 objetos. Use dimensões reais. Consulte Regiao em Schemas.',contentMediaType:'application/json',contentSchema:{oneOf:[ref('Regiao'),{...array(ref('Regiao')),minItems:1,maxItems:10}]},example:JSON.stringify(example)};
   a.requestBody.description='Apenas image é obrigatório. Deixe os demais campos ausentes para uma análise avulsa.';
   for(const status of [200,201])if(a.responses[status]){
     a.responses[status].headers={Location:{schema:text,description:'URL do resultado criado ou recuperado.'},'X-Idempotent-Replay':{schema:text,description:'true quando a análise foi recuperada por idempotência.'}};
     if(a.deprecated)Object.assign(a.responses[status].headers,{Deprecation:{schema:text,description:'Indica rota descontinuada.'},Link:{schema:text,description:'Rota sucessora.'}});
   }
 }
 for(const path of ['/ai-analysis','/generate-pdf'])json(path).additionalProperties=false;
 Object.assign(json('/ai-analysis').properties.prompt,{minLength:1,description:'Texto não vazio, até 16.000 caracteres. O envio ao provedor configurado exige autorização.',example:'Resuma apenas os dados deste ensaio sintético.'});
 Object.assign(json('/generate-pdf').properties.latex_code,{minLength:1,description:'Documento LaTeX completo. Até 1.500.000 caracteres. Comandos inseguros são recusados.',example:'\\documentclass{article}\n\\begin{document}\nTeste Heal+\n\\end{document}'});
 op('/generate-pdf').description='Requer perfil nurse, doctor ou admin. Envie JSON e receba application/pdf. Não envie dados reais.';
 op('/generate-pdf').responses[504]={description:'Tempo de compilação excedido'};
 const mask={...text,contentEncoding:'base64',contentMediaType:'image/png',description:'Máscara RGBA em PNG base64, alinhada à imagem orientada.'};
 const stage=value=>({...text,const:value});
 const hash={...text,pattern:'^[0-9a-f]{64}$'};
 schemas.Evento={oneOf:[
 object({stage:stage('image'),width:int,height:int}),
 object({stage:stage('roi'),mask,pixels:int,score:{...unit,description:'Média das saídas na região. Sem calibração clínica.'}}),
 object({stage:stage('tissue'),mask,counts:{...array(int),minItems:6,maxItems:6,description:'Pixels de fundo, indeterminado, granulação, esfacelo, necrose e epitelização, nesta ordem.'}}),
 object({stage:stage('result'),review:{const:true},low_signal:bool,elapsed_ms:int,versions:object({roi:hash,tissue:hash})}),
 object({stage:stage('abstain'),reason:{const:'area'}}),object({stage:stage('error')})]};
 paths['/neural-analysis']={post:{tags:['Pesquisa'],summary:'Segmentar ferida e tecidos em tempo real',
 description:'Exclusivo do staging. Valida a sessão na API Java e executa LR-ASPP e U-Net em memória. Sem persistência. Envie os bytes da imagem no corpo. Cada linha NDJSON é um Evento. Sequência image → roi → tissue → result. abstain ou error encerram o fluxo sem resultado clínico.',
 parameters:[{in:'header',name:'X-Research-Consent',required:true,description:'Confirme explicitamente o processamento de uma imagem sintética.',schema:{type:'string',enum:['true']}}],
 requestBody:{required:true,description:'Arquivo estático até 10 MiB e 12 MP. Lados de 64 a 8.192 pixels. Não use multipart.',content:Object.fromEntries(['image/jpeg','image/png','image/webp'].map(t=>[t,{schema:{type:'string',format:'binary'}}]))},
 responses:{200:{description:'Fluxo de eventos. Consulte Evento em Schemas.',content:{'application/x-ndjson':{schema:{type:'string',description:'Um objeto Evento por linha.'},example:'{"stage":"image","width":512,"height":384}\n'}}},
 ...Object.fromEntries(Object.entries({400:'Corpo vazio ou sem tamanho',401:'Sessão inválida',403:'Consentimento ou origem recusados',413:'Arquivo grande demais',415:'MIME incompatível',422:'Imagem inválida',429:'Capacidade excedida',503:'Serviço indisponível'}).map(([n,description])=>[n,{description,content:{'application/json':{schema:object({status:int})}}}]))}}};
 for(const [route,methods] of Object.entries(paths))for(const [method,a] of Object.entries(methods)){
   a.operationId=method+'_'+route.replace(/[^a-zA-Z]+/g,'_').replace(/^_|_$/g,'');
   for(const [code,r] of Object.entries(a.responses))if(+code>=400&&!r.content)r.content={'application/problem+json':{schema:ref('Problema')}};
   if(a.requestBody)for(const media of Object.values(a.requestBody.content))for(const field of Object.values(media.schema.properties||{}))if(!field.description)throw Error('Missing field documentation '+route);
 }
}
