import AsyncStorage from '@react-native-async-storage/async-storage';

export type UltronSettings = {
  voiceEnabled: boolean;
  visualMode: 'FACE' | 'CORE';
  introEnabled: boolean;
  voiceIdentifier?: string;
  voiceProfile: 'ANDROID_MALE' | 'YAZGI';
};

const KEY = 'ultron.settings.v3';
const PREVIOUS_KEY = 'ultron.settings.v2';
const LEGACY_KEY = 'ultron.settings.v1';
export const DEFAULT_SETTINGS: UltronSettings = {
  voiceEnabled: false,
  visualMode: 'FACE',
  introEnabled: true,
  voiceIdentifier: undefined,
  voiceProfile: 'YAZGI',
};

export async function readSettings(): Promise<UltronSettings> {
  try {
    let raw = await AsyncStorage.getItem(KEY);
    let migrated = false;
    if (!raw) {
      raw = await AsyncStorage.getItem(PREVIOUS_KEY);
      if (!raw) raw = await AsyncStorage.getItem(LEGACY_KEY);
      migrated = !!raw;
    }
    if (!raw) return DEFAULT_SETTINGS;
    const parsed = JSON.parse(raw) as Partial<UltronSettings>;
    const settings: UltronSettings = {
      // On the first upgrade, default to text-only while preserving the user's other preferences.
      voiceEnabled: migrated ? false : typeof parsed.voiceEnabled === 'boolean' ? parsed.voiceEnabled : DEFAULT_SETTINGS.voiceEnabled,
      visualMode: parsed.visualMode === 'CORE' ? 'CORE' : 'FACE',
      introEnabled: typeof parsed.introEnabled === 'boolean' ? parsed.introEnabled : DEFAULT_SETTINGS.introEnabled,
      voiceIdentifier: typeof parsed.voiceIdentifier === 'string' ? parsed.voiceIdentifier : undefined,
      voiceProfile: migrated ? 'YAZGI' : parsed.voiceProfile === 'ANDROID_MALE' ? 'ANDROID_MALE' : 'YAZGI',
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
