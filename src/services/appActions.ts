import { Alert } from 'react-native';
import { UltronVoice } from '../../modules/ultron-voice';

function normalize(value: string): string {
  return value.toLocaleLowerCase('tr-TR')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/ı/g, 'i')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function requestedApp(text: string): string | null {
  const value = text.trim().replace(/[.!?]+$/g, '');
  const patterns = [
    /^(.+?)\s+uygulamasını\s+aç$/i,
    /^(.+?)\s+uygulamasını\s+başlat$/i,
    /^(.+?)['’]?u\s+aç$/i,
    /^(.+?)['’]?ü\s+aç$/i,
    /^(.+?)['’]?yı\s+aç$/i,
    /^(.+?)['’]?yi\s+aç$/i,
    /^(.+?)\s+aç$/i,
  ];
  for (const pattern of patterns) {
    const match = value.match(pattern);
    if (match?.[1]?.trim()) return match[1].trim();
  }
  return null;
}

export async function handleAppLaunchCommand(text: string): Promise<boolean> {
  const wantedName = requestedApp(text);
  if (!wantedName) return false;
  try {
    const apps = await UltronVoice.getInstalledApps();
    const wanted = normalize(wantedName);
    const matches = apps.filter(app => {
      const label = normalize(app.label);
      return label === wanted || label.startsWith(wanted) || wanted.startsWith(label);
    });
    if (!matches.length) {
      Alert.alert('Uygulama bulunamadı', `“${wantedName}” adlı açılabilir bir uygulama bulamadım.`);
      return true;
    }
    const launch = (packageName: string) => {
      void UltronVoice.launchApp(packageName).catch(() =>
        Alert.alert('Uygulama açılamadı', 'Android bu uygulamayı başlatamadı.'),
      );
    };
    if (matches.length === 1) {
      launch(matches[0].packageName);
      return true;
    }
    Alert.alert('Hangi uygulama?', `“${wantedName}” için birden fazla eşleşme buldum.`, [
      ...matches.slice(0, 3).map(app => ({ text: app.label, onPress: () => launch(app.packageName) })),
      { text: 'İptal', style: 'cancel' as const },
    ]);
    return true;
  } catch {
    Alert.alert('Uygulama listesi alınamadı', 'Android uygulama listesini okuyamadı.');
    return true;
  }
}
