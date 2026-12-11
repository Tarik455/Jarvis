import * as Contacts from 'expo-contacts/legacy';
import * as Clipboard from 'expo-clipboard';
import { Alert, Linking } from 'react-native';

type Channel = 'whatsapp' | 'instagram';

function normalize(value: string): string {
  return value.toLocaleLowerCase('tr-TR')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/ı/g, 'i')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function parseCommand(text: string): { channel: Channel; recipient: string; message: string } | null {
  const match = text.trim().match(/^(whatsapp|instagram)(?:['’])?(?:tan|dan|ten|den)\s+(.+?)(?:['’])?(?:ya|ye|a|e)\s+(.+)$/i);
  if (!match) return null;
  const channel = match[1].toLocaleLowerCase('tr-TR') as Channel;
  const recipient = match[2].trim();
  const message = match[3].trim().replace(/\s+diye\s+(?:sor|yaz|ilet)$/i, '').trim();
  if (!recipient || !message) return null;
  return { channel, recipient, message };
}

function openWhatsApp(phone: string, message: string): void {
  const digits = phone.replace(/\D/g, '');
  const url = `whatsapp://send?phone=${digits}&text=${encodeURIComponent(message)}`;
  Linking.openURL(url).catch(() => {
    Linking.openURL(`https://wa.me/${digits}?text=${encodeURIComponent(message)}`)
      .catch(() => Alert.alert('WhatsApp açılamadı', 'WhatsApp cihazda bulunamadı veya bağlantı desteklenmiyor.'));
  });
}

async function handleWhatsApp(recipient: string, message: string): Promise<void> {
  const permission = await Contacts.requestPermissionsAsync();
  if (!permission.granted) {
    Alert.alert('Kişi izni gerekli', 'WhatsApp kişisini rehberden bulabilmem için ULTRON’un Kişiler iznine ihtiyacı var.');
    return;
  }
  const result = await Contacts.getContactsAsync({
    fields: [Contacts.Fields.Name, Contacts.Fields.PhoneNumbers],
    pageSize: 2000,
  });
  const wanted = normalize(recipient);
  const matches = result.data
    .map(contact => ({ contact, name: contact.name ?? '' }))
    .filter(item => {
      const candidate = normalize(item.name);
      return candidate === wanted || candidate.startsWith(wanted) || wanted.startsWith(candidate);
    })
    .filter(item => item.contact.phoneNumbers?.some(phone => phone.number));
  if (!matches.length) {
    Alert.alert('Kişi bulunamadı', `“${recipient}” adına kayıtlı ve telefon numarası bulunan bir kişi bulamadım.`);
    return;
  }
  const confirm = (contact: typeof matches[number]['contact']) => {
    const phone = contact.phoneNumbers?.find(item => item.number)?.number;
    if (!phone) return;
    Alert.alert(
      'WhatsApp mesajını onayla',
      `Alıcı: ${contact.name}\n\nMesaj:\n${message}\n\nWhatsApp sohbeti açılacak. Mesajı uygulamada kontrol edip sen göndereceksin.`,
      [
        { text: 'İptal', style: 'cancel' },
        { text: 'WhatsApp’ı aç', onPress: () => openWhatsApp(phone, message) },
      ],
    );
  };
  if (matches.length === 1) {
    confirm(matches[0].contact);
    return;
  }
  Alert.alert(
    'Hangi kişi?',
    `“${recipient}” için birden fazla eşleşme buldum.`,
    [
      ...matches.slice(0, 2).map(item => ({
        text: item.name,
        onPress: () => confirm(item.contact),
      })),
      { text: 'İptal', style: 'cancel' as const },
    ],
  );
}

async function handleInstagram(recipient: string, message: string): Promise<void> {
  const handle = recipient.replace(/^@/, '').trim();
  if (!/^[a-zA-Z0-9._]{1,30}$/.test(handle)) {
    Alert.alert(
      'Instagram kullanıcı adı gerekli',
      'Instagram’da kişiyi rehber telefon numarasıyla güvenilir biçimde eşleştiremiyorum. Komutu “Instagram’dan @kullaniciadi’na mesaj” biçiminde söyle.',
    );
    return;
  }
  Alert.alert(
    'Instagram mesajını onayla',
    `Alıcı: @${handle}\n\nMesaj:\n${message}\n\nMesaj panoya kopyalanacak ve Instagram sohbeti açılacak. Mesajı yapıştırıp sen göndereceksin.`,
    [
      { text: 'İptal', style: 'cancel' },
      {
        text: 'Instagram’ı aç',
        onPress: () => {
          void Clipboard.setStringAsync(message).then(() =>
            Linking.openURL(`https://ig.me/m/${encodeURIComponent(handle)}`)
              .catch(() => Linking.openURL(`https://www.instagram.com/${encodeURIComponent(handle)}/`)),
          ).catch(() => Alert.alert('İşlem tamamlanamadı', 'Mesaj panoya kopyalanamadı.'));
        },
      },
    ],
  );
}

export async function handleCommunicationCommand(text: string): Promise<boolean> {
  const command = parseCommand(text);
  if (!command) return false;
  try {
    if (command.channel === 'whatsapp') {
      await handleWhatsApp(command.recipient, command.message);
    } else {
      await handleInstagram(command.recipient, command.message);
    }
  } catch {
    Alert.alert('İşlem tamamlanamadı', 'Kişi veya mesajlaşma uygulaması açılamadı.');
  }
  return true;
}
