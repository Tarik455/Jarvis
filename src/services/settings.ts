import AsyncStorage from '@react-native-async-storage/async-storage';

export type UltronSettings = {
  voiceEnabled: boolean;
  visualMode: 'FACE' | 'CORE';
  introEnabled: boolean;
  voiceIdentifier?: string;
  voiceProfile: 'ANDROID_MALE' | 'SUPERTONIC_MALE_02';
  speechRate: number;
};

const KEY = 'ultron.settings.v6';
const PREVIOUS_KEY = 'ultron.settings.v5';
const LEGACY_KEY = 'ultron.settings.v4';
const OLDER_KEY = 'ultron.settings.v3';
const OLDEST_KEY = 'ultron.settings.v2';
const ANCIENT_KEY = 'ultron.settings.v1';

export const DEFAULT_SETTINGS: UltronSettings = {
  voiceEnabled: false,
  visualMode: 'FACE',
  introEnabled: true,
  voiceIdentifier: undefined,
  voiceProfile: 'SUPERTONIC_MALE_02',
  speechRate: 1.0,
};

export async function readSettings(): Promise<UltronSettings> {
  try {
    let raw = await AsyncStorage.getItem(KEY);
    let migrated = false;
    if (!raw) {
      raw = await AsyncStorage.getItem(PREVIOUS_KEY);
      if (!raw) raw = await AsyncStorage.getItem(LEGACY_KEY);
      if (!raw) raw = await AsyncStorage.getItem(OLDER_KEY);
      if (!raw) raw = await AsyncStorage.getItem(OLDEST_KEY);
      if (!raw) raw = await AsyncStorage.getItem(ANCIENT_KEY);
      migrated = !!raw;
    }
    if (!raw) return DEFAULT_SETTINGS;
    const parsed = JSON.parse(raw) as Partial<UltronSettings> & { voiceProfile?: string };
    const settings: UltronSettings = {
      voiceEnabled: typeof parsed.voiceEnabled === 'boolean' ? parsed.voiceEnabled : DEFAULT_SETTINGS.voiceEnabled,
      visualMode: parsed.visualMode === 'CORE' ? 'CORE' : 'FACE',
      introEnabled: typeof parsed.introEnabled === 'boolean' ? parsed.introEnabled : DEFAULT_SETTINGS.introEnabled,
      voiceIdentifier: typeof parsed.voiceIdentifier === 'string' ? parsed.voiceIdentifier : undefined,
      // Preserve an explicit Android TTS choice. Previous Yazgi installs migrate
      // to Supertonic M2 without deleting the old Yazgi files from device storage.
      voiceProfile: parsed.voiceProfile === 'ANDROID_MALE' ? 'ANDROID_MALE' : 'SUPERTONIC_MALE_02',
      speechRate: typeof parsed.speechRate === 'number' ? Math.min(1.3, Math.max(0.7, parsed.speechRate)) : 1.0,
    };
    if (migrated) await AsyncStorage.setItem(KEY, JSON.stringify(settings));
    return settings;
  } catch {
    return DEFAULT_SETTINGS;
  }
}

export async function writeSettings(settings: UltronSettings) {
  await AsyncStorage.setItem(KEY, JSON.stringify(settings));
}
