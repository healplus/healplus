import {readFileSync,writeFileSync} from 'node:fs';
import assert from 'node:assert/strict';
const result=JSON.parse(readFileSync('../../../../contracts/clinical/wound-analysis-result.schema.json','utf8').replaceAll('#/$defs/','#/components/schemas/'));
const schemas={...result.$defs,Resultado:result};
delete result.$defs;delete result.$id;
const paths={};
const text={type:'string'},uuid={...text,format:'uuid'},binary={...text,format:'binary'};
const obj=(properties,required=[])=>({type:'object',properties,required});
const json=schema=>({'application/json':{schema}});
const body=schema=>({required:true,content:json(schema)});
const analysis={$ref:'#/components/schemas/Resultado'};
const errors={400:'Entrada inválida',401:'Sessão ausente ou expirada',403:'Acesso negado',404:'Registro não encontrado',409:'Conflito de contexto ou idempotência',413:'Limite de tamanho excedido',415:'Formato não aceito',422:'Conteúdo inválido',429:'Limite de solicitações atingido',503:'Dependência indisponível'};
function add(tag,method,path,summary,response,extra={},codes=[400,401,403,429,503]){
 const id=path.match(/\{(\w+)\}/)?.[1];
 const responses=Object.fromEntries(codes.map(c=>[c,{description:errors[c]}]));
 responses[response?200:204]=response?{description:'Sucesso',content:json(response)}:{description:'Sessão encerrada'};
 (paths[path]??={})[method]={tags:[tag],summary,responses,...(id?{parameters:[{name:id,in:'path',required:true,schema:uuid}]}:{}),...extra};
 return responses;
}
add('Sessão','get','/health','Verificar disponibilidade do Java',obj({status:{const:'ok'},service:{const:'heal-clinical-api'}}),{security:[]},[]);
add('Sessão','post','/auth/logout','Encerrar a sessão atual',null);
add('Análises','get','/wound-analyses/capabilities','Consultar recursos habilitados',obj({api_version:{...text,example:'1.1.0'}}));
add('Análises','get','/wound-analyses/{analysisId}','Consultar análise por identificador',analysis,{},[401,403,404,429,503]);
for(const legacy of [false,true]){
 const answers=add('Análises','post',legacy?'/analyze':'/wound-analyses',legacy?'Compatibilidade com clientes antigos':'Analisar e gravar imagem de teste',analysis,{
 deprecated:legacy,description:'Grava o resultado. Use somente imagem sintética. Ao repetir a operação, mantenha a mesma chave e o mesmo conteúdo.',
 parameters:[{in:'header',name:'Idempotency-Key',schema:{...text,minLength:8,maxLength:128}}],
 requestBody:{required:true,content:{'multipart/form-data':{schema:obj({image:binary,patient_id:uuid,evaluation_id:uuid,roi_payload:{...text,description:'Regiões de interesse em JSON'}},['image'])}}}
 },Object.keys(errors));
 if(!legacy){answers[201]={...answers[200],description:'Análise criada'};answers[200].description='Repetição idempotente';}
}
const ai='Use somente dados fictícios. A operação pode enviar o texto ao provedor configurado.';
add('Assistente','post','/ai-chat','Enviar uma mensagem',obj({response:text,conversation_id:uuid,timestamp:text,source:text}),{description:ai,requestBody:body(obj({message:{...text,maxLength:4000},conversation_id:uuid,context:obj({patient_id:uuid})},['message']))});
add('Análises','post','/ai-analysis','Solicitar apoio à análise',obj({response:text}),{description:ai,requestBody:body(obj({prompt:{...text,maxLength:16000}},['prompt']))});
const list={type:'array',items:{type:'object'}};
add('Assistente','get','/ai-chat/history','Listar conversas da conta',obj({conversations:list}));
add('Assistente','get','/ai-chat/history/{conversationId}','Consultar mensagens',obj({messages:list,conversation_id:uuid}),{},[400,401,403,404,429,503]);
add('Assistente','delete','/ai-chat/history/{conversationId}','Excluir uma conversa',obj({deleted:{type:'boolean'},conversation_id:uuid}),{description:'Exclusão persistente. Verifique o identificador antes de executar.'},[400,401,403,404,429,503]);
add('Relatórios','post','/generate-pdf','Gerar relatório em PDF',binary,{requestBody:body(obj({latex_code:{...text,maxLength:1500000}},['latex_code']))},[400,401,403,413,422,429,503])[200].content={'application/pdf':{schema:binary}};
const spec={openapi:'3.1.0',info:{title:'Heal+ • API clínica Java',version:'1.1.0',description:'Ambiente de testes. Use somente dados sintéticos. Teste GET /health sem autenticação. Para rotas protegidas, informe apenas o token de acesso do Supabase em Authorize. Nunca informe a senha. O token não é salvo pelo Swagger. A API Java recebe as chamadas em /api/v1 por meio do proxy local.'},servers:[{url:'/api/clinical'}],security:[{Supabase:[]}],components:{securitySchemes:{Supabase:{type:'http',scheme:'bearer',bearerFormat:'JWT'}},schemas},paths};
const root='../../heal-clinical-api/src/main/java/br/org/redisus/heal/clinical/';
const mapped=['chat/Analysis','chat/Chat','chat/Session','pdf/Pdf','wound/WoundAnalysis'].flatMap(name=>[...readFileSync(root+name+'Controller.java','utf8').matchAll(/@(Get|Post|Delete)Mapping\("\/api\/v1([^"]+)"/g)].map(([,method,path])=>method.toLowerCase()+path));
assert.deepEqual(mapped.sort(),Object.entries(paths).flatMap(([path,ops])=>Object.keys(ops).map(m=>m+path)).sort());
for(const path of Object.keys(paths)) if(path.startsWith('/ai-chat')) delete paths[path];
import {describeApi} from './detail-openapi.mjs';
describeApi(spec);
writeFileSync('swagger/openapi.json',JSON.stringify(spec,null,2));
console.log(Object.values(paths).flatMap(Object.keys).length,'active operations');
