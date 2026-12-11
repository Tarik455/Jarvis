import { initLlama } from 'llama.rn';
import * as FileSystem from 'expo-file-system/legacy';

export const MODEL = {
  id: 'qwen35-08b-q4km',
  name: 'Qwen 3.5 0.8B · Q4_K_M',
  parameters: '0.8B',
  sizeLabel: '542 MB',
  sizeBytes: 542_000_000,
  url: 'https://huggingface.co/axteam/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf',
  sha256: 'b4e71cb32694733ba40c69e595a0524dfbc2cabe3c28fb7fef99eed4cf8730bf',
  filename: 'qwen3.5-0.8b-q4_k_m.gguf',
};

const modelUri = () => `${FileSystem.documentDirectory}models/${MODEL.filename}`;
let context: Awaited<ReturnType<typeof initLlama>> | null = null;

export async function getInstalledModelPath(): Promise<string | null> {
  const path = modelUri();
  const info = await FileSystem.getInfoAsync(path);
  return info.exists && typeof info.size === 'number' && info.size > 500_000_000 ? path : null;
}

export async function downloadModel(onProgress: (progress: number) => void) {
  const directory = `${FileSystem.documentDirectory}models/`;
  await FileSystem.makeDirectoryAsync(directory, { intermediates: true });
  const target = modelUri();
  const existing = await FileSystem.getInfoAsync(target);
  if (existing.exists && typeof existing.size === 'number' && existing.size > 500_000_000) {
    onProgress(1);
    return target;
  }
  if (existing.exists) await FileSystem.deleteAsync(target, { idempotent: true });
  const task = FileSystem.createDownloadResumable(
    MODEL.url,
    target,
    { headers: { 'User-Agent': 'ULTRON-Mobile/1.0' } },
    event => onProgress(event.totalBytesExpectedToWrite > 0
      ? event.totalBytesWritten / event.totalBytesExpectedToWrite
      : 0),
  );
  const result = await task.downloadAsync();
  if (!result?.uri) throw new Error('Model indirilemedi. İnternet bağlantısını kontrol et.');
  const info = await FileSystem.getInfoAsync(result.uri);
  if (!info.exists || typeof info.size !== 'number' || info.size < 500_000_000) {
    await FileSystem.deleteAsync(result.uri, { idempotent: true });
    throw new Error('İndirilen model dosyası eksik veya bozuk görünüyor. Yeniden dene.');
  }
  onProgress(1);
  return result.uri;
}

export async function loadLocalModel(path?: string) {
  if (context) return context;
  const modelPath = path ?? await getInstalledModelPath();
  if (!modelPath) throw new Error('Önce model dosyasını indirmen gerekiyor.');
  context = await initLlama({
    model: modelPath,
    n_ctx: 2048,
    n_batch: 128,
    n_threads: 4,
    n_gpu_layers: 0,
    use_mlock: false,
    use_mmap: true,
  });
  return context;
}

function cleanModelAnswer(raw: string): string {
  // Qwen can emit private reasoning blocks. Never display or save those blocks.
  return raw
    .replace(/<think>[\s\S]*?<\/think>/gi, '')
    .replace(/<analysis>[\s\S]*?<\/analysis>/gi, '')
    .replace(/<think>[\s\S]*$/gi, '')
    .replace(/<analysis>[\s\S]*$/gi, '')
    .replace(/^\s*(?:analysis|thinking|reasoning)\s*[:：-]\s*/i, '')
    .trim();
}

export async function askLocalModel(
  messages: { role: 'system' | 'user' | 'assistant'; content: string }[],
) {
  if (!context) throw new Error('Yerel model henüz yüklenmedi.');
  const result = await context.completion({
    messages,
    n_predict: 384,
    enable_thinking: false,
    reasoning_format: 'none',
    temperature: 0.7,
    top_p: 0.9,
    top_k: 30,
    stop: ['<|im_end|>', '<|endoftext|>', '<|end_of_turn|>'],
  });
  return cleanModelAnswer(result.text);
}

export async function unloadLocalModel() {
  if (context) {
    await context.release();
    context = null;
  }
}

export async function deleteLocalModel() {
  await unloadLocalModel();
  const path = modelUri();
  await FileSystem.deleteAsync(path, { idempotent: true });
}
