import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import exampleSource from '../../../../../../contracts/clinical/examples/wound-analysis-result.example.json?raw';
import type { Roi } from '../../lib/types';
import { woundAnalysisPipeline } from '../../services/ai/woundAnalysisPipeline';
import { cropImageByRoi, type RoiCropResult } from '../../services/ai/roiCropService';
import type { HealAnalyzerResult } from '../../services/ai/heal-analyzer-service';

vi.mock('../../lib/getAccessToken', () => ({ getAccessToken: vi.fn(async () => 'test-token') }));
vi.mock('../../services/ai/roiCropService', () => ({ cropImageByRoi: vi.fn() }));
vi.mock('../../services/ai/imageQualityService', async importOriginal => ({
  ...(await importOriginal<typeof import('../../services/ai/imageQualityService')>()),
  evaluateRoiImageQuality: () => ({
    status: 'good', score: 90, issues: [], preprocessing: [],
    metrics: { width: 360, height: 360, brightness: 90, contrast: 40, sharpness: 10 }
  })
}));
vi.mock('../../services/ai/woundInputValidationService', async importOriginal => ({
  ...(await importOriginal<typeof import('../../services/ai/woundInputValidationService')>()),
  validateWoundRoi: () => ({
    isValid: true, woundLikelihood: 0.95, reason: '', issues: [], areaRatio: 0.2, features: {}
  })
}));
vi.mock('../../services/ai/woundSegmentationService', async importOriginal => ({
  ...(await importOriginal<typeof import('../../services/ai/woundSegmentationService')>()),
  segmentWoundRoi: () => ({ method: 'manual_roi_mask', limited: true })
}));

const responseExample = JSON.parse(exampleSource) as HealAnalyzerResult;
const automaticRoi: HealAnalyzerResult['roi'] = {
  source: 'automatic', confirmed: false, area_ratio: 0.28, area_px: 2800,
  analysis_bounding_box: { x: 0.1, y: 0.1, width: 0.5, height: 0.6 }
};

function automaticReply(overrides: Partial<HealAnalyzerResult> = {}) {
  return { ...responseExample, api_version: '1.1.0', roi: automaticRoi, ...overrides };
}

const file = new File(['synthetic test'], 'synthetic.png', { type: 'image/png' });
const analyze = (rois: Roi[] = [], automatic = true) => woundAnalysisPipeline.run({
  patient: null,
  assessment: null,
  previousAssessments: [],
  image: file,
  rois,
  automaticRoi: automatic
});
const fetchMock = vi.fn<typeof fetch>();

function capabilities(version = '1.1.0') {
  return new Response(JSON.stringify({ api_version: version }), { status: 200 });
}

function reply(result: HealAnalyzerResult, automatic = true) {
  if (automatic) fetchMock.mockResolvedValueOnce(capabilities());
  fetchMock.mockResolvedValueOnce(new Response(JSON.stringify(result), { status: 201 }));
}

const roi = { id: 'region-1', points: [{ x: 0.1, y: 0.1 }, { x: 0.6, y: 0.1 }, { x: 0.3, y: 0.6 }] } as Roi;

beforeEach(() => {
  fetchMock.mockReset();
  vi.mocked(cropImageByRoi).mockReset();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => vi.unstubAllGlobals());

describe('woundAnalysisPipeline automatic ROI', () => {
  it('sends the original photo with no manual coordinates and shows only a provisional contour', async () => {
    reply(automaticReply());

    const result = await analyze();

    const [capabilitiesUrl, preflight] = fetchMock.mock.calls[0];
    expect(String(capabilitiesUrl)).toMatch(/\/wound-analyses\/capabilities$/);
    expect(preflight?.body).toBeUndefined();
    const [url, request] = fetchMock.mock.calls[1];
    expect(String(url)).toMatch(/\/wound-analyses$/);
    expect(request?.body).toBeInstanceOf(FormData);
    const body = request?.body as FormData;
    expect(body.get('image')).toBe(file);
    expect(body.has('roi_payload')).toBe(false);
    expect(cropImageByRoi).not.toHaveBeenCalled();
    expect(result).toMatchObject({
      roiMode: 'automatic', canAnalyze: true, segmentation: { method: 'clinical_backend', limited: true },
      tissueClassification: { enabled: false, classes: [] }
    });
    expect(result.segmentation.overlayUrl).toBe(responseExample.visuals?.detection?.data_url);
    expect(result.segmentation.maskUrl).toBeUndefined();
    expect(result.segmentation.computedPercentages).toBeUndefined();
  });

  it.each([
    ['rejected photo', { is_valid_wound: false, rejection_reason: 'no candidate', tissues: [],
      visuals: { detection: null, segmentation: null, combined: null, attention: null } }],
    ['missing boundary', { roi: null }],
    ['full-frame fallback', { roi: { ...automaticRoi, area_ratio: 1 } }],
    ['missing preview', { visuals: { ...responseExample.visuals, detection: null } }]
  ] satisfies Array<[string, Partial<HealAnalyzerResult>]>)('blocks %s and offers a manual marking', async (_reason, overrides) => {
    reply(automaticReply(overrides));
    const result = await analyze();
    expect(result.canAnalyze).toBe(false);
    expect(result.blockedReason).toMatch(/marque a ferida manualmente/i);
    expect(result.segmentation.overlayUrl).toBeUndefined();
    expect(result.tissueClassification.classes).toEqual([]);
  });

  it('does not upload the photo to a legacy API', async () => {
    fetchMock.mockResolvedValueOnce(capabilities('1.0.0'));
    const result = await analyze();
    expect(result.canAnalyze).toBe(false);
    expect(result.blockedReason).toMatch(/indisponível/);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[0][1]?.body).toBeUndefined();
  });

  it('does not trust a legacy response if the server version changes after the preflight', async () => {
    reply(automaticReply({ api_version: '1.0.0' }));
    const result = await analyze();
    expect(result.canAnalyze).toBe(false);
    expect(result.blockedReason).toMatch(/indisponível/);
    expect(result.segmentation.overlayUrl).toBeUndefined();
  });

  it('does not invent a contour after a request failure', async () => {
    fetchMock.mockResolvedValueOnce(capabilities()).mockRejectedValueOnce(new Error('test failure'));
    const result = await analyze();
    expect(result.canAnalyze).toBe(false);
    expect(result.blockedReason).toMatch(/indisponível/);
    expect(result.segmentation.overlayUrl).toBeUndefined();
  });

  it('keeps explicit manual coordinates and the normal manual result', async () => {
    vi.mocked(cropImageByRoi).mockResolvedValue({
      file, width: 360, height: 360, cropRoiPoints: roi.points
    } as RoiCropResult);
    reply(responseExample, false);

    const result = await analyze([roi]);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const body = fetchMock.mock.calls[0][1]?.body as FormData;
    expect(body.has('roi_payload')).toBe(true);
    expect(JSON.parse(String(body.get('roi_payload'))).confirmed).toBe(true);
    expect(result.roiMode).toBeUndefined();
    expect(result.canAnalyze).toBe(true);
    expect(result.selectedRoi).toBe(roi);
  });

  it('does not call the server if neither manual nor automatic analysis has been chosen', async () => {
    expect((await analyze([], false)).canAnalyze).toBe(false);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
