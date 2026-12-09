import { useCallback, useEffect, useRef, useState } from 'react';

import { generateAiReply } from '../chat/aiChatService';
import {
  clearAiProviderConfig,
  loadAiProviderConfig,
  saveAiProviderConfig,
  type AiProviderConfig
} from '../chat/aiProvider';
import {
  createAiTransmissionAuthorization,
  recordAiTransmissionConsent,
  toAiTransmissionReceipt
} from '../chat/externalTransmission';
import { CLINICAL_ANALYSIS_SYSTEM_PROMPT } from './analysisPrompts';
import { requestServerAnalysis, SERVER_ANALYSIS_FAILURE } from './serverAnalysis';

export type AnalysisSource = 'server' | 'byok';

export interface AnalysisRequest {
  prompt: string;
  /** Identificador técnico da conversa no serviço do Heal+; nunca enviado ao provedor externo. */
  conversationId: string;
}

export interface ClinicalAiAnalysis {
  source: AnalysisSource;
  setSource: (source: AnalysisSource) => void;
  result: string | null;
  error: string | null;
  loading: boolean;
  providerConfig: AiProviderConfig | null;
  providerDialogOpen: boolean;
  pendingTransmission: AnalysisRequest | null;
  generate: (request: AnalysisRequest) => void;
  confirmTransmission: () => void;
  cancelTransmission: () => void;
  openProviderDialog: () => void;
  closeProviderDialog: () => void;
  saveProvider: (config: AiProviderConfig) => void;
  removeProvider: () => void;
  reset: () => void;
}

const SIGN_IN_REQUIRED = 'Entre novamente para usar a sua conta de IA.';

/**
 * Análise generativa de apoio à decisão para relatórios, comparação e Heal Analyzer.
 * A origem externa usa somente a credencial da própria pessoa (BYOK, isolada por usuário no
 * sessionStorage) e exige autorização explícita a cada envio; não existe chave do projeto.
 */
export function useClinicalAiAnalysis(userId: string | null | undefined): ClinicalAiAnalysis {
  const [source, setSource] = useState<AnalysisSource>('server');
  const [result, setResult] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [providerConfig, setProviderConfig] = useState<AiProviderConfig | null>(
    () => (userId ? loadAiProviderConfig(userId) : null)
  );
  const [providerDialogOpen, setProviderDialogOpen] = useState(false);
  const [pendingTransmission, setPendingTransmission] = useState<AnalysisRequest | null>(null);
  const controllerRef = useRef<AbortController | null>(null);

  const reset = useCallback(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    setResult(null);
    setError(null);
    setLoading(false);
    setPendingTransmission(null);
  }, []);

  // Troca de usuário: descarta resultado, envio pendente e credencial da pessoa anterior.
  useEffect(() => {
    reset();
    setProviderDialogOpen(false);
    setProviderConfig(userId ? loadAiProviderConfig(userId) : null);
  }, [reset, userId]);

  useEffect(() => () => controllerRef.current?.abort(), []);

  const run = useCallback((task: (signal: AbortSignal) => Promise<string>, failure: (error: unknown) => string) => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setLoading(true);
    setError(null);
    task(controller.signal)
      .then(text => {
        if (!controller.signal.aborted) setResult(text);
      })
      .catch(reason => {
        if (!controller.signal.aborted) setError(failure(reason));
      })
      .finally(() => {
        if (controllerRef.current === controller) {
          controllerRef.current = null;
          setLoading(false);
        }
      });
  }, []);

  const generate = useCallback((request: AnalysisRequest) => {
    if (source === 'server') {
      run(
        signal => requestServerAnalysis({
          prompt: request.prompt,
          systemPrompt: CLINICAL_ANALYSIS_SYSTEM_PROMPT,
          conversationId: request.conversationId,
          signal
        }),
        () => SERVER_ANALYSIS_FAILURE
      );
      return;
    }
    if (!userId) {
      setError(SIGN_IN_REQUIRED);
      return;
    }
    setError(null);
    setPendingTransmission(request);
    if (!providerConfig) setProviderDialogOpen(true);
  }, [providerConfig, run, source, userId]);

  const confirmTransmission = useCallback(() => {
    const request = pendingTransmission;
    const config = providerConfig;
    if (!request || !config || !userId) return;
    setPendingTransmission(null);

    const authorization = createAiTransmissionAuthorization(config, false);
    recordAiTransmissionConsent(userId, toAiTransmissionReceipt(authorization));
    run(
      signal => generateAiReply({
        config,
        messages: [{ role: 'user', content: request.prompt }],
        systemPrompt: CLINICAL_ANALYSIS_SYSTEM_PROMPT,
        thinkingLevel: 'minimal',
        signal,
        authorization
      }),
      // generateAiReply só lança mensagens próprias, sem chave, prompt nem dados clínicos.
      reason => (reason instanceof Error ? reason.message : 'Não foi possível gerar a análise.')
    );
  }, [pendingTransmission, providerConfig, run, userId]);

  const saveProvider = useCallback((config: AiProviderConfig) => {
    if (!userId) return;
    try {
      saveAiProviderConfig(userId, config);
      setProviderConfig(config);
      setProviderDialogOpen(false);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : 'Não foi possível salvar a conta de IA.');
    }
  }, [userId]);

  const removeProvider = useCallback(() => {
    if (userId) clearAiProviderConfig(userId);
    setProviderConfig(null);
    setPendingTransmission(null);
    setProviderDialogOpen(false);
  }, [userId]);

  const closeProviderDialog = useCallback(() => {
    setProviderDialogOpen(false);
    if (!providerConfig) setPendingTransmission(null);
  }, [providerConfig]);

  return {
    source,
    setSource,
    result,
    error,
    loading,
    providerConfig,
    providerDialogOpen,
    pendingTransmission,
    generate,
    confirmTransmission,
    cancelTransmission: () => setPendingTransmission(null),
    openProviderDialog: () => setProviderDialogOpen(true),
    closeProviderDialog,
    saveProvider,
    removeProvider,
    reset
  };
}
