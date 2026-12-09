import { getAccessToken } from '../../lib/getAccessToken';
import { validateClinicalAiOutput } from '../chat/clinicalOutputPolicy';
import { MAX_ANALYSIS_PROMPT_CHARS } from './analysisPrompts';

export const SERVER_ANALYSIS_FAILURE =
  'O serviço de análise do Heal+ não respondeu. Tente novamente em instantes.';

interface ServerAnalysisInput {
  prompt: string;
  signal?: AbortSignal;
  fetchImpl?: typeof fetch;
}

/**
 * Análise pelo serviço clínico do Heal+ (`/api/clinical/ai-analysis`), com a sessão da pessoa.
 * O servidor aplica a própria instrução de sistema e não grava o prompt no histórico do chat.
 */
export async function requestServerAnalysis(input: ServerAnalysisInput): Promise<string> {
  if (input.prompt.length > MAX_ANALYSIS_PROMPT_CHARS) throw new Error(SERVER_ANALYSIS_FAILURE);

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
    const response = await (input.fetchImpl ?? fetch)('/api/clinical/ai-analysis', {
      method: 'POST',
      headers,
      body: JSON.stringify({ prompt: input.prompt }),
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
