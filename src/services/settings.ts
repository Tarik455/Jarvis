import AsyncStorage from '@react-native-async-storage/async-storage';

export type UltronSettings = {
  onlineResearch: boolean;
  voiceEnabled: boolean;
  visualMode: 'FACE' | 'CORE' | 'HOLOGRAM';
  introEnabled: boolean;
  voiceIdentifier?: string;
};

const KEY = 'ultron.settings.v1';
export const DEFAULT_SETTINGS: UltronSettings = {
  onlineResearch: false,
  voiceEnabled: true,
  visualMode: 'HOLOGRAM',
  introEnabled: true,
  voiceIdentifier: undefined,
};

export async function readSettings(): Promise<UltronSettings> {
  try {
    const raw = await AsyncStorage.getItem(KEY);
    if (!raw) return DEFAULT_SETTINGS;
    const parsed = JSON.parse(raw) as Partial<UltronSettings>;
    return {
      onlineResearch: typeof parsed.onlineResearch === 'boolean' ? parsed.onlineResearch : DEFAULT_SETTINGS.onlineResearch,
      voiceEnabled: typeof parsed.voiceEnabled === 'boolean' ? parsed.voiceEnabled : DEFAULT_SETTINGS.voiceEnabled,
      visualMode: parsed.visualMode === 'CORE' || parsed.visualMode === 'HOLOGRAM' ? parsed.visualMode : 'FACE',
      introEnabled: typeof parsed.introEnabled === 'boolean' ? parsed.introEnabled : DEFAULT_SETTINGS.introEnabled,
      voiceIdentifier: typeof parsed.voiceIdentifier === 'string' ? parsed.voiceIdentifier : undefined,
    };
  } catch {
    return DEFAULT_SETTINGS;
  }
}

export async function writeSettings(settings: UltronSettings) {
  await AsyncStorage.setItem(KEY, JSON.stringify(settings));
}
