import { requireNativeModule, EventEmitter } from 'expo-modules-core';

type VoiceEvents = {
  onWakeWord: (event: { phrase: string }) => void;
  onRecognizedText: (event: { text: string }) => void;
  onVoiceStatus: (event: { status: string }) => void;
  onNotificationPosted: (event: { app: string; title: string; text: string; packageName: string }) => void;
};

const NativeVoice = requireNativeModule('UltronVoice');
const emitter = new EventEmitter<VoiceEvents>(NativeVoice);

export const UltronVoice = {
  installModel: (): Promise<string> => NativeVoice.installModel(),
  isModelInstalled: (): Promise<boolean> => NativeVoice.isModelInstalled(),
  startWakeWord: (): Promise<boolean> => NativeVoice.startWakeWord(),
  stopWakeWord: (): Promise<boolean> => NativeVoice.stopWakeWord(),
  hasNotificationAccess: (): Promise<boolean> => NativeVoice.hasNotificationAccess(),
  openNotificationAccessSettings: (): Promise<boolean> => NativeVoice.openNotificationAccessSettings(),
  setNotificationReadAloud: (enabled: boolean): Promise<boolean> => NativeVoice.setNotificationReadAloud(enabled),
  getRecentNotifications: (): Promise<{ id: string; packageName: string; app: string; title: string; text: string; postedAt: number }[]> => NativeVoice.getRecentNotifications(),
  getInstalledApps: (): Promise<{ packageName: string; label: string }[]> => NativeVoice.getInstalledApps(),
  launchApp: (packageName: string): Promise<boolean> => NativeVoice.launchApp(packageName),
  addListener: emitter.addListener.bind(emitter),
};
