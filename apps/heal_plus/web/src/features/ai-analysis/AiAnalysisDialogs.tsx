import { ShieldCheck } from 'lucide-react';

import { Modal } from '../../components/ui/Modal';
import { AiProviderDialog } from '../chat/AiProviderDialog';
import { getAiProviderDefinition } from '../chat/aiProvider';
import { aiTransmissionDestination } from '../chat/externalTransmission';
import type { ClinicalAiAnalysis } from './useClinicalAiAnalysis';

/** Configuração da conta de IA da pessoa e autorização única de cada envio externo. */
export function AiAnalysisDialogs({ analysis }: { analysis: ClinicalAiAnalysis }) {
  const config = analysis.providerConfig;
  const consentOpen = Boolean(analysis.pendingTransmission && config && !analysis.providerDialogOpen);

  return (
    <>
      <AiProviderDialog
        open={analysis.providerDialogOpen}
        config={config}
        onClose={analysis.closeProviderDialog}
        onSave={analysis.saveProvider}
        onRemove={analysis.removeProvider}
      />

      {config ? (
        <Modal
          open={consentOpen}
          onClose={analysis.cancelTransmission}
          title="Enviar esta avaliação para a sua conta de IA?"
          size="md"
        >
          <div className="space-y-5">
            <div className="flex items-start gap-3 rounded-2xl bg-heal-softBlue/70 p-4 dark:bg-blue-950/20">
              <ShieldCheck aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0 text-heal-blue" />
              <div className="text-sm">
                <p className="font-bold text-heal-ink dark:text-white">
                  Envio único para {getAiProviderDefinition(config.provider).label}
                </p>
                <p className="mt-1 break-all text-xs text-heal-muted dark:text-zinc-400">
                  Destino: {aiTransmissionDestination(config)}
                </p>
                <p className="mt-1 text-xs text-heal-muted dark:text-zinc-400">
                  Finalidade: apoio à decisão clínica. A resposta exige validação profissional.
                </p>
              </div>
            </div>

            <div className="rounded-xl border border-emerald-200 bg-emerald-50 p-3 text-xs text-emerald-900 dark:border-emerald-900 dark:bg-emerald-950/40 dark:text-emerald-200">
              Serão enviados apenas os achados clínicos e técnicos desta avaliação. Nome, documentos,
              data de nascimento, datas das avaliações e imagens não são enviados.
            </div>

            <p className="text-xs leading-relaxed text-heal-muted dark:text-zinc-400">
              A chave da sua conta fica somente nesta sessão do navegador. Esta autorização vale para um único envio.
            </p>

            <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
              <button
                className="rounded-xl border border-heal-line px-4 py-2.5 text-sm font-bold text-heal-ink hover:bg-heal-canvas dark:border-zinc-700 dark:text-white dark:hover:bg-zinc-800"
                onClick={analysis.cancelTransmission}
                type="button"
              >
                Não enviar
              </button>
              <button
                className="rounded-xl bg-heal-blue px-4 py-2.5 text-sm font-bold text-slate-950 hover:bg-heal-blue/90"
                onClick={analysis.confirmTransmission}
                type="button"
              >
                Autorizar e enviar uma vez
              </button>
            </div>
          </div>
        </Modal>
      ) : null}
    </>
  );
}
