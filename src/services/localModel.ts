import * as FileSystem from 'expo-file-system/legacy';
import { UltronGemma } from '../../modules/ultron-gemma';

export const MODEL = {
  id: 'gemma-4-e4b-it-litertlm',
  name: 'Gemma 4 E4B · LiteRT-LM',
  parameters: 'E4B',
  sizeLabel: '3.65 GB',
  sizeBytes: 3_650_000_000,
  url: 'https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm',
  filename: 'gemma-4-e4b-it.litertlm',
};

const modelUri = () => `${FileSystem.documentDirectory}models/${MODEL.filename}`;
const MIN_MODEL_BYTES = 3_400_000_000;
const LEGACY_QWEN_FILES = ['qwen3.5-2b-q4_k_m.gguf', 'qwen3.5-0.8b-q4_k_m.gguf'];
let loaded = false;

export async function getInstalledModelPath(): Promise<string | null> {
  const path = modelUri();
  const info = await FileSystem.getInfoAsync(path);
  const valid = info.exists && typeof info.size === 'number' && info.size >= MIN_MODEL_BYTES;
  if (!valid) return null;
  try {
    await UltronGemma.verifyModel(path);
  } catch {
    await FileSystem.deleteAsync(path, { idempotent: true });
    return null;
  }
  await Promise.all(LEGACY_QWEN_FILES.map(filename =>
    FileSystem.deleteAsync(`${FileSystem.documentDirectory}models/${filename}`, { idempotent: true }).catch(() => {})
  ));
  return path;
}

export async function downloadModel(onProgress: (progress: number) => void) {
  const directory = `${FileSystem.documentDirectory}models/`;
  await FileSystem.makeDirectoryAsync(directory, { intermediates: true });
  const target = modelUri();
  const existing = await FileSystem.getInfoAsync(target);

  if (existing.exists && typeof existing.size === 'number' && existing.size >= MIN_MODEL_BYTES) {
    try {
      await UltronGemma.verifyModel(target);
      onProgress(1);
      return target;
    } catch {
      await FileSystem.deleteAsync(target, { idempotent: true });
    }
  }
  if (existing.exists) await FileSystem.deleteAsync(target, { idempotent: true });

  const task = FileSystem.createDownloadResumable(
    MODEL.url,
    target,
    { headers: { 'User-Agent': 'ULTRON-Mobile/1.0' } },
    event => onProgress(
      event.totalBytesExpectedToWrite > 0
        ? event.totalBytesWritten / event.totalBytesExpectedToWrite
        : 0
    ),
  );

  const result = await task.downloadAsync();
  if (!result?.uri) throw new Error('Gemma indirilemedi. İnternet bağlantısını kontrol et.');
  const info = await FileSystem.getInfoAsync(result.uri);
  if (!info.exists || typeof info.size !== 'number' || info.size < MIN_MODEL_BYTES) {
    await FileSystem.deleteAsync(result.uri, { idempotent: true });
    throw new Error('İndirilen Gemma dosyası eksik görünüyor. Yeniden dene.');
  }
  try {
    await UltronGemma.verifyModel(result.uri);
  } catch (error) {
    await FileSystem.deleteAsync(result.uri, { idempotent: true });
    throw error;
  }
  // Keep the old Qwen model until Gemma is fully downloaded and validated.
  // Once Gemma is safe to use, remove the obsolete Qwen files to reclaim storage.
  await Promise.all(LEGACY_QWEN_FILES.map(filename =>
    FileSystem.deleteAsync(`${directory}${filename}`, { idempotent: true }).catch(() => {})
  ));
  onProgress(1);
  return result.uri;
}

export async function loadLocalModel(path?: string) {
  if (loaded && await UltronGemma.isModelLoaded()) return true;
  const modelPath = path ?? await getInstalledModelPath();
  if (!modelPath) throw new Error('Önce Gemma 4 E4B modelini indirmen gerekiyor.');
  await UltronGemma.loadModel(modelPath);
  loaded = true;
  return true;
}

function cleanModelAnswer(raw: string): string {
  return raw
    .replace(/<think>[\s\S]*?<\/think>/gi, '')
    .replace(/<analysis>[\s\S]*?<\/analysis>/gi, '')
    .replace(/^\s*(?:analysis|thinking|reasoning)\s*[:：-]\s*/i, '')
    .trim();
}

export async function askLocalModel(
  messages: { role: 'system' | 'user' | 'assistant'; content: string }[],
) {
  if (!loaded || !(await UltronGemma.isModelLoaded())) {
    throw new Error('Gemma henüz belleğe yüklenmedi.');
  }
  const answer = await UltronGemma.generate(messages);
  return cleanModelAnswer(answer);
}

export async function unloadLocalModel() {
  await UltronGemma.unloadModel();
  loaded = false;
}

export async function deleteLocalModel() {
  await unloadLocalModel();
  await FileSystem.deleteAsync(modelUri(), { idempotent: true });
}
