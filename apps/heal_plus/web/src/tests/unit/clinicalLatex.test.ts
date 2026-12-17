import { describe, expect, it } from 'vitest';
import { generateLatex } from '../../features/reports/clinicalLatex';
import type { Evaluation, Patient } from '../../lib/types';

const patient = { name:'Teste & Cia',birthDate:'2001-09-08',email:'private@example.com' } as Patient;
const evaluation = {
  date:'2026-12-16',notes:'100% #1 _ {teste} \\input{arquivo}',painLevel:0,
  timers:{tissue:'Teste | 10 cm²'},images:[{downloadURL:'https://example.com/image'}]
} as unknown as Evaluation;

describe('Relatório clínico', () => {
  it('escapa campos e preserva zero, acentos e data brasileira', () => {
    const tex = generateLatex(patient,evaluation,null,false,'conteúdo restrito',true);
    for(const value of ['Teste \\& Cia','0 / 10','16/12/2026','100\\%','\\textbackslash{}input','cm$^2$']) expect(tex).toContain(value);
    for(const value of ['\\input{','example.com','conteúdo restrito','undefined']) expect(tex).not.toContain(value);
  });
  it('não cria itens soltos e só usa mídia incorporada na compilação', () => {
    const image = 'data:image/png;base64,AAAA';
    const e = {...evaluation,signature:image};
    expect(generateLatex(patient,e,null,false,null)).not.toContain(image);
    const tex = generateLatex(patient,e,null,true,'- **Revisão**',true);
    expect(tex).toContain(image);
    expect(tex).toContain('\\textbf{Revisão}');
    expect(tex).not.toContain('\\item');
  });
});
