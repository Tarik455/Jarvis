import { requireNativeModule, EventEmitter } from 'expo-modules-core';

type VoiceEvents = {
  onWakeWord: (event: { phrase: string }) => void;
  onRecognizedText: (event: { text: string }) => void;
  onVoiceStatus: (event: { status: string }) => void;
};

const NativeVoice = requireNativeModule('UltronVoice');
const emitter = new EventEmitter<VoiceEvents>(NativeVoice);

export const UltronVoice = {
  installModel: (): Promise<string> => NativeVoice.installModel(),
  isModelInstalled: (): Promise<boolean> => NativeVoice.isModelInstalled(),
  startWakeWord: (): Promise<boolean> => NativeVoice.startWakeWord(),
  stopWakeWord: (): Promise<boolean> => NativeVoice.stopWakeWord(),
  addListener: emitter.addListener.bind(emitter),
};
