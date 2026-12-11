import AsyncStorage from '@react-native-async-storage/async-storage';

export type UltronSettings = {
  onlineResearch: boolean;
  voiceEnabled: boolean;
  visualMode: 'FACE' | 'CORE' | 'HOLOGRAM';
  introEnabled: boolean;
  voiceIdentifier?: string;
};

const KEY = 'ultron.settings.v2';
const LEGACY_KEY = 'ultron.settings.v1';
export const DEFAULT_SETTINGS: UltronSettings = {
  onlineResearch: false,
  voiceEnabled: false,
  visualMode: 'HOLOGRAM',
  introEnabled: true,
  voiceIdentifier: undefined,
};

export async function readSettings(): Promise<UltronSettings> {
  try {
    let raw = await AsyncStorage.getItem(KEY);
    let migrated = false;
    if (!raw) {
      raw = await AsyncStorage.getItem(LEGACY_KEY);
      migrated = !!raw;
    }
    if (!raw) return DEFAULT_SETTINGS;
    const parsed = JSON.parse(raw) as Partial<UltronSettings>;
    const settings: UltronSettings = {
      onlineResearch: typeof parsed.onlineResearch === 'boolean' ? parsed.onlineResearch : DEFAULT_SETTINGS.onlineResearch,
      // On the first upgrade, default to text-only while preserving the user's other preferences.
      voiceEnabled: migrated ? false : typeof parsed.voiceEnabled === 'boolean' ? parsed.voiceEnabled : DEFAULT_SETTINGS.voiceEnabled,
      visualMode: parsed.visualMode === 'CORE' || parsed.visualMode === 'HOLOGRAM' ? parsed.visualMode : 'FACE',
      introEnabled: typeof parsed.introEnabled === 'boolean' ? parsed.introEnabled : DEFAULT_SETTINGS.introEnabled,
      voiceIdentifier: typeof parsed.voiceIdentifier === 'string' ? parsed.voiceIdentifier : undefined,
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
