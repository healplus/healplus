import { getAccessToken } from '../../lib/getAccessToken';
import { validateClinicalAiOutput } from '../chat/clinicalOutputPolicy';

export const SERVER_ANALYSIS_FAILURE =
  'O serviço de análise do Heal+ não respondeu. Tente novamente em instantes.';

interface ServerAnalysisInput {
  prompt: string;
  systemPrompt: string;
  conversationId: string;
  signal?: AbortSignal;
  fetchImpl?: typeof fetch;
}

/** Análise pelo serviço clínico do Heal+ (`/api/clinical/ai-chat`), com a sessão da pessoa. */
export async function requestServerAnalysis(input: ServerAnalysisInput): Promise<string> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  if (import.meta.env.VITE_HEAL_ANALYZER_LOCAL_MODE !== 'true') {
    try {
      headers.Authorization = `Bearer ${await getAccessToken()}`;
    } catch {
      // Sem sessão o backend responde 401, tratado abaixo como falha genérica.
    }
  }

  let text = '';
  try {
    const response = await (input.fetchImpl ?? fetch)('/api/clinical/ai-chat', {
      method: 'POST',
      headers,
      body: JSON.stringify({
        message: `System instruction: ${input.systemPrompt}\n\nUser request: ${input.prompt}`,
        conversation_id: input.conversationId,
        context: {}
      }),
      signal: input.signal
    });
    if (!response.ok) throw new Error(SERVER_ANALYSIS_FAILURE);
    const payload = (await response.json()) as { response?: unknown };
    text = typeof payload.response === 'string' ? payload.response : '';
  } catch (error) {
    if (input.signal?.aborted) throw error;
    throw new Error(SERVER_ANALYSIS_FAILURE);
  }
  return validateClinicalAiOutput(text).text;
}
