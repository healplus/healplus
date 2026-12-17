import type { Evaluation, Patient, UserProfile } from '../../lib/types';

const symbols: Record<string,string> = {
  '\\': '\\textbackslash{}', '~': '\\textasciitilde{}', '^': '\\textasciicircum{}',
  '≥': '$\\geq$', '≤': '$\\leq$', '→': '$\\rightarrow$', '±': '$\\pm$',
  '×': '$\\times$', '°': '$^{\\circ}$', '²': '$^2$', '³': '$^3$', '•': '\\textbullet{}',
  '–': '--', '—': '---', '−': '-', '…': '...', 'µ':'$\\mu$'
};

function escapeText(value: string) {
  return value.normalize('NFC').replace(/[\u0000-\u001f]+/g,' ')
    .replace(/([^\s]{26})(?=\S)/gu, '$1\u200b')
    .replace(/[\\{}%$&#_^~²³±µ×°\u200b]|[^\x20-\x7e\xa0-\xff]/gu, ch =>
      ch === '\u200b' ? '\\allowbreak{}' : symbols[ch] ?? (ch.charCodeAt(0)<128 ? '\\'+ch : '[?]'));
}

function paragraphs(value: string) {
  return value.split(/\r?\n/).map(line => {
    const body = escapeText(line.trim().replace(/^#{1,6}\s+/, ''))
      .replace(/\*\*([^*]+)\*\*/g,'\\textbf{$1}');
    return /^(?:-|\*)\s/.test(body) ? '\\textbullet{} '+body.slice(2) : body;
  }).filter(Boolean).join('\\par\n');
}

const date = (s:string) => escapeText(s?.replace(/^(\d{4})-(\d\d)-(\d\d).*$/, '$3/$2/$1') || 'Não informado');
const section = (label:string) => '\\section*{\\large\\color{sea}'+label+'}';
const row = (key:string, value?:string) =>
  '\\hangindent=40mm\\hangafter=1\\makebox[40mm][l]{\\small\\bfseries '+key+'}'+escapeText(value?.trim() || 'Não informado')+'\\par';
const embedded = (url?:string) => url && /^data:image\/(?:png|jpeg);base64,[\w+/]+=*$/.test(url) ? url : null;
const fields = {tissue:'Tecido',infection:'Infecção',moisture:'Umidade',edge:'Bordas',repair:'Reparo',social:'Fatores sociais'};

export function generateLatex(patient:Patient, evaluation:Evaluation, profile:UserProfile|null,
  includeAi:boolean, aiText:string|null, media=false):string {
  const e=evaluation;
  const photo=media && embedded(e.images?.[0]?.downloadURL);
  const signature=media && embedded(e.signature);
  const timers=Object.entries(fields).map(([key,label]) =>
    row(label,e.timers?.[key as keyof Evaluation['timers']]?.split('|').map(s=>s.trim()).filter(Boolean).join(' · '))).join('\n');
  const text=String.raw`\documentclass[10pt,a4paper]{article}
\usepackage[T1]{fontenc}
\usepackage[margin=20mm,top=25mm,bottom=24mm,headheight=17pt]{geometry}
\usepackage{graphicx,xcolor,helvet,fancyhdr}
\renewcommand{\familydefault}{\sfdefault}
\definecolor{brand}{HTML}{50C3F7}
\definecolor{sea}{HTML}{075B80}
\definecolor{ink}{HTML}{183447}
\pagestyle{fancy}\fancyhf{}
\fancyhead[L]{\large\bfseries Heal\textcolor{sea}{+}}
\fancyhead[R]{\small Avaliação de ferida\quad\textbf{${date(e.date)}}}
\fancyfoot[L]{\footnotesize Confidencial \enspace / \enspace Uso clínico}
\fancyfoot[R]{\footnotesize Página \thepage}
\renewcommand{\headrule}{\color{brand}\hrule height 1.6pt}
\renewcommand{\footrulewidth}{0.3pt}
\setlength{\parindent}{0pt}
\setlength{\parskip}{3pt}
\begin{document}
\color{ink}\raggedright\raggedbottom
{\LARGE\bfseries Relatório de avaliação\par}
\vspace{3mm}
${row('Paciente',patient.name)}
${row('Nascimento',date(patient.birthDate))}
${row('Profissional',profile?.displayName)}
${section('Características da lesão')}
${row('Localização',e.woundLocation)}
${row('Etiologia',e.woundEtiology)}
${row('Dor',e.painLevel == null ? undefined : e.painLevel+' / 10')}
${row('Exsudato',[e.exudateAmount,e.exudateType].filter(Boolean).join(' · '))}
${row('Bordas',e.borderCharacteristics)}
${row('Pele perilesional',e.periwoundSkin)}
${row('Sinais de infecção',e.infectionSigns?.join(', '))}
${section('Avaliação TIMERS')}
${timers}
${e.notes?.trim()?section('Observações')+'\n'+paragraphs(e.notes):''}
${e.carePlan?.trim()?section('Plano de cuidados')+'\n'+paragraphs(e.carePlan):''}
${photo ? String.raw`\begin{center}\includegraphics[width=105mm,height=67mm,keepaspectratio]{${photo}}\par\small Registro fotográfico da avaliação\end{center}` : ''}
${includeAi && aiText?.trim()?section('Apoio de IA para revisão profissional')+'\n'+paragraphs(aiText):''}
\par\vspace{6mm}
\begin{minipage}{\linewidth}\centering
${signature ? String.raw`\includegraphics[height=12mm,width=55mm,keepaspectratio]{${signature}}\par` : '\\vspace{10mm}'}
\rule{70mm}{0.4pt}\par\small Assinatura do profissional
\end{minipage}
\end{document}`;
  return text;
}
