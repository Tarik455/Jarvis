import { requireNativeModule } from 'expo-modules-core';

type ChatMessage = {
  role: 'system' | 'user' | 'assistant';
  content: string;
};

const NativeGemma = requireNativeModule('UltronGemma');

export const UltronGemma = {
  isModelLoaded: (): Promise<boolean> => NativeGemma.isModelLoaded(),
  verifyModel: (path: string): Promise<boolean> => NativeGemma.verifyModel(path),
  loadModel: (path: string): Promise<boolean> => NativeGemma.loadModel(path),
  generate: (messages: ChatMessage[]): Promise<string> =>
    NativeGemma.generate(JSON.stringify(messages)),
  unloadModel: (): Promise<boolean> => NativeGemma.unloadModel(),
};
