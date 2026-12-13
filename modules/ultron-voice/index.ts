import { requireNativeModule, EventEmitter } from 'expo-modules-core';

type VoiceEvents = {
  onWakeWord: (event: { phrase: string }) => void;
  onRecognizedText: (event: { text: string }) => void;
  onVoiceStatus: (event: { status: string }) => void;
  onNotificationPosted: (event: { app: string; title: string; text: string; packageName: string }) => void;
  onIncomingCall: (event: { title: string; text: string; hasAnswerAction: boolean; hasRejectAction: boolean }) => void;
  onDictationResult: (event: { text: string }) => void;
  onDictationStatus: (event: { status: string; code?: number }) => void;
};

const NativeVoice = requireNativeModule('UltronVoice');
const emitter = new EventEmitter<VoiceEvents>(NativeVoice);

export const UltronVoice = {
  installModel: (): Promise<string> => NativeVoice.installModel(),
  isModelInstalled: (): Promise<boolean> => NativeVoice.isModelInstalled(),
  startWakeWord: (): Promise<boolean> => NativeVoice.startWakeWord(),
  stopWakeWord: (): Promise<boolean> => NativeVoice.stopWakeWord(),
  setWakeWordPaused: (paused: boolean): Promise<boolean> => NativeVoice.setWakeWordPaused(paused),
  startDictation: (): Promise<boolean> => NativeVoice.startDictation(),
  stopDictation: (): Promise<boolean> => NativeVoice.stopDictation(),
  consumeWakeChatRequest: (): Promise<boolean> => NativeVoice.consumeWakeChatRequest(),
  consumeWakeCommand: (): Promise<string> => NativeVoice.consumeWakeCommand(),
  hasNotificationAccess: (): Promise<boolean> => NativeVoice.hasNotificationAccess(),
  isNotificationListenerConnected: (): Promise<boolean> => NativeVoice.isNotificationListenerConnected(),
  isIgnoringBatteryOptimizations: (): Promise<boolean> => NativeVoice.isIgnoringBatteryOptimizations(),
  openAppBatterySettings: (): Promise<boolean> => NativeVoice.openAppBatterySettings(),
  openNotificationAccessSettings: (): Promise<boolean> => NativeVoice.openNotificationAccessSettings(),
  setNotificationReadAloud: (enabled: boolean): Promise<boolean> => NativeVoice.setNotificationReadAloud(enabled),
  getNotificationReadAloud: (): Promise<boolean> => NativeVoice.getNotificationReadAloud(),
  performCallNotificationAction: (action: 'accept' | 'reject'): Promise<boolean> => NativeVoice.performCallNotificationAction(action),
  placeCall: (phone: string): Promise<boolean> => NativeVoice.placeCall(phone),
  openCallAccessibilitySettings: (): Promise<boolean> => NativeVoice.openCallAccessibilitySettings(),
  getInstagramDmCandidates: (): Promise<string[]> => NativeVoice.getInstagramDmCandidates(),
  getSelectedInstagramDms: (): Promise<string[]> => NativeVoice.getSelectedInstagramDms(),
  setSelectedInstagramDms: (chats: string[]): Promise<boolean> => NativeVoice.setSelectedInstagramDms(chats),
  setNotificationVoiceIdentifier: (identifier: string): Promise<boolean> => NativeVoice.setNotificationVoiceIdentifier(identifier),
  isSupertonicModelPackInstalled: (): Promise<boolean> => NativeVoice.isSupertonicModelPackInstalled(),
  installSupertonicModelPack: (): Promise<string> => NativeVoice.installSupertonicModelPack(),
  setVoiceProfile: (profile: 'ANDROID_MALE' | 'SUPERTONIC_MALE_04'): Promise<boolean> => NativeVoice.setVoiceProfile(profile),
  setSpeechRate: (rate: number): Promise<number> => NativeVoice.setSpeechRate(rate),
  getSpeechRate: (): Promise<number> => NativeVoice.getSpeechRate(),
  getVoiceProfile: (): Promise<'ANDROID_MALE' | 'SUPERTONIC_MALE_04'> => NativeVoice.getVoiceProfile(),
  speak: (text: string): Promise<boolean> => NativeVoice.speak(text),
  stopSpeaking: (): Promise<boolean> => NativeVoice.stopSpeaking(),
  getWhatsAppChatCandidates: (): Promise<string[]> => NativeVoice.getWhatsAppChatCandidates(),
  getSelectedWhatsAppChats: (): Promise<string[]> => NativeVoice.getSelectedWhatsAppChats(),
  setSelectedWhatsAppChats: (chats: string[]): Promise<boolean> => NativeVoice.setSelectedWhatsAppChats(chats),
  getInstalledApps: (): Promise<{ packageName: string; label: string }[]> => NativeVoice.getInstalledApps(),
  launchApp: (packageName: string): Promise<boolean> => NativeVoice.launchApp(packageName),
  addListener: emitter.addListener.bind(emitter),
};
