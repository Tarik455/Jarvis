import * as Contacts from 'expo-contacts';
import { Alert, Linking, PermissionsAndroid, Platform } from 'react-native';
import { UltronVoice } from '../../modules/ultron-voice';

function normalize(value: string): string {
  return value.toLocaleLowerCase('tr-TR').normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/ı/g, 'i').replace(/[^a-z0-9]+/g, ' ').trim();
}
function parseRecipient(text: string): string | null {
  const value = text.toLocaleLowerCase('tr-TR').trim().replace(/[.!?…]+$/g, '');
  const match = value.match(/^(?:lütfen\s+)?(.+?)\s+(?:telefonla\s+)?ara$|^ara\s+(.+)$/i);
  const recipient = (match?.[1] ?? match?.[2] ?? '').trim();
  return recipient.length >= 2 ? recipient : null;
}
function contactSearchName(recipient: string): string {
  const aliases: Record<string, string> = { annem: 'anne', annemi: 'anne', babam: 'baba', babamı: 'baba', babami: 'baba', abim: 'abi', abimi: 'abi', ablam: 'abla', ablamı: 'abla', ablami: 'abla', kardeşim: 'kardesim', kardeşimi: 'kardesim', eşim: 'esim', eşimi: 'esim' };
  return normalize(aliases[normalize(recipient)] ?? recipient);
}
export async function handlePhoneCallCommand(text: string): Promise<boolean> {
  const recipient = parseRecipient(text);
  if (!recipient) return false;
  if (Platform.OS !== 'android') { Alert.alert('Telefon araması', 'Bu arama akışı şu anda Android için hazırlanmıştır.'); return true; }
  try {
    const permission = await Contacts.requestPermissionsAsync();
    if (!permission.granted) { Alert.alert('Kişi izni gerekli', 'Arayacağın kişiyi rehberden bulabilmem için Kişiler iznine ihtiyacım var.'); return true; }
    const result = await Contacts.getContactsAsync({ fields: [Contacts.Fields.Name, Contacts.Fields.PhoneNumbers], pageSize: 2000 });
    const wanted = contactSearchName(recipient);
    const matches = result.data.map(contact => ({ contact, name: contact.name ?? '' }))
      .filter(item => { const candidate = normalize(item.name); return candidate.length >= 2 && (candidate === wanted || candidate.startsWith(wanted) || wanted.startsWith(candidate)); })
      .filter(item => item.contact.phoneNumbers?.some(phone => phone.number?.trim()));
    if (!matches.length) { Alert.alert('Kişi bulunamadı', '“' + recipient + '” için rehberde telefon numarası bulunan bir eşleşme bulamadım. Kişinin rehberde kayıtlı adıyla tekrar söyleyebilirsin.'); return true; }
    const startCall = (contact: typeof matches[number]['contact']) => {
      const phone = contact.phoneNumbers?.find(item => item.number?.trim())?.number?.trim();
      if (!phone) return;
      Alert.alert('Aramayı onayla', contact.name + '\n' + phone + '\n\nBu kişiyi şimdi aramak istiyor musun?', [
        { text: 'İptal', style: 'cancel' },
        { text: 'Ara', onPress: async () => {
          try { const granted = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.CALL_PHONE); if (granted === PermissionsAndroid.RESULTS.GRANTED) await UltronVoice.placeCall(phone); else await Linking.openURL('tel:' + phone); }
          catch { try { await Linking.openURL('tel:' + phone); } catch { Alert.alert('Arama başlatılamadı', 'Telefon uygulaması açılamadı.'); } }
        }}
      ]);
    };
    if (matches.length === 1) startCall(matches[0].contact);
    else Alert.alert('Hangi kişiyi arayayım?', '“' + recipient + '” için birden fazla eşleşme buldum.', [...matches.slice(0, 3).map(item => ({ text: item.name, onPress: () => startCall(item.contact) })), { text: 'İptal', style: 'cancel' as const }]);
  } catch { Alert.alert('Arama hazırlanamadı', 'Rehber okunamadı veya arama isteği işlenemedi.'); }
  return true;
}
