import React, { useEffect, useState } from 'react';
import { SafeAreaView, View, Text, TextInput, Pressable, ScrollView, StyleSheet, Linking, Alert, Platform } from 'react-native';
import * as Speech from 'expo-speech';
import * as Calendar from 'expo-calendar';
import * as Notifications from 'expo-notifications';
import * as SQLite from 'expo-sqlite';
import { StatusBar } from 'expo-status-bar';
import * as NavigationBar from 'expo-navigation-bar';
import { PermissionsAndroid } from 'react-native';

import { searchWeb, type WebSource } from './src/services/webSearch';
import { ULTRON_PERSONALITY } from './src/config/personality';
type Message = { id: number; role: 'user' | 'assistant'; text: string };
const dbPromise = SQLite.openDatabaseAsync('ultron.db');
const red = '#ef3038';
const muted = '#8c929d';

async function initDb() {
  const db = await dbPromise;
  await db.execAsync('CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT NOT NULL, text TEXT NOT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP)');
}
async function loadMessages(): Promise<Message[]> {
  const db = await dbPromise;
  return db.getAllAsync<Message>('SELECT id, role, text FROM messages ORDER BY id DESC LIMIT 60');
}
async function saveMessage(role: Message['role'], text: string) {
  const db = await dbPromise;
  await db.runAsync('INSERT INTO messages (role, text) VALUES (?, ?)', role, text);
}

export default function App() {
  const [tab, setTab] = useState('CORE');
  const [prompt, setPrompt] = useState('');
  const [messages, setMessages] = useState<Message[]>([]);
  const [busy, setBusy] = useState(false);
  const [voice, setVoice] = useState(true);
  const [visual, setVisual] = useState<'FACE' | 'CORE'>('FACE');
  const [sources, setSources] = useState<WebSource[]>([]);
  const [online, setOnline] = useState(false);
  const [researchEnabled, setResearchEnabled] = useState(true);

  useEffect(() => {
    initDb().then(loadMessages).then(setMessages).catch(() => {});
    // Immersive layout: hide Android system bars; a swipe from the edge reveals them temporarily.
    NavigationBar.setBehaviorAsync('overlay-swipe').catch(() => {});
    NavigationBar.setVisibilityAsync('hidden').catch(() => {});
  }, []);

  const speak = (text: string) => {
    if (voice) Speech.speak(text, { language: 'tr-TR', rate: 0.94, pitch: 0.82 });
  };
  const send = async () => {
    const text = prompt.trim();
    if (!text || busy) return;
    setPrompt(''); setBusy(true);
    const user: Message = { id: Date.now(), role: 'user', text };
    setMessages(old => [user, ...old]);
    await saveMessage('user', text);
    let answer = '';
    try {
      if (!researchEnabled) {
        setSources([]); setOnline(false);
        answer = 'Çevrimdışı mod seçili. Sohbet geçmişin cihazda saklanıyor; ancak yerel dil modeli henüz yüklenmediği için serbest biçimli yapay zekâ yanıtı veremiyorum. Yerel model kurulduğunda bu mod internetsiz çalışacak.';
      } else {
      const results = await searchWeb(text);
      setSources(results);
      setOnline(true);
      if (results.length) {
        answer = 'İnternet taraması tamamlandı. Bulduğum sonuçlar:\n\n' +
          results.map((item, index) => `${index + 1}. ${item.title}\n${item.extract}`).join('\n\n') +
          '\n\nKaynakları açarak doğrula. Arama sonuçları tek başına kesin doğruluk garantisi değildir.';
      } else {
        answer = 'Bağlantı kuruldu ancak bu sorgu için uygun bir Wikipedia sonucu bulamadım. Şimdilik kapsamlı web arama sağlayıcısı entegre edilmedi.';
      }
      }
    } catch {
      setOnline(false);
      setSources([]);
      answer = 'İnternet bağlantısına erişemedim. Bağlantını kontrol et. Çevrimdışı yerel yapay zekâ motoru henüz bu sürüme bağlanmadı.';
    }
    const bot: Message = { id: Date.now() + 1, role: 'assistant', text: answer };
    setMessages(old => [bot, user, ...old]);
    await saveMessage('assistant', answer);
    speak(answer); setBusy(false);
  };

  const openApp = async (url: string, label: string) => {
    try {
      // Android package-visibility rules can make canOpenURL return false for valid links.
      // Open HTTPS links directly so Android can route them to the installed app or browser.
      await Linking.openURL(url);
    } catch {
      Alert.alert(label, 'Bağlantı açılamadı. İnternet bağlantısını ve varsayılan uygulama ayarlarını kontrol et.');
    }
  };
  const requestMicrophone = async () => {
    try {
      const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO, {
        title: 'ULTRON mikrofon izni', message: 'Sesli komutları algılamak için mikrofon erişimi gerekir.', buttonPositive: 'İzin ver', buttonNegative: 'Şimdi değil'
      });
      Alert.alert('Mikrofon', result === PermissionsAndroid.RESULTS.GRANTED ? 'Mikrofon izni verildi. Ses tanıma motoru ayrıca kurulmalıdır.' : 'Mikrofon izni verilmedi.');
    } catch { Alert.alert('Mikrofon', 'İzin isteği açılamadı.'); }
  };
  const dial = () => Alert.alert('Arama', 'Telefon uygulamasını açıp numarayı senin onayına bırakacağım.', [
    { text: 'Vazgeç', style: 'cancel' }, { text: 'Telefonu aç', onPress: () => openApp('tel:', 'Telefon') }
  ]);
  const sms = () => Alert.alert('Mesaj', 'SMS uygulamasını açacağım. Mesajı kontrol edip sen gönderirsin.', [
    { text: 'Vazgeç', style: 'cancel' }, { text: 'Mesajları aç', onPress: () => openApp('sms:', 'Mesajlar') }
  ]);
  const addCalendar = async () => {
    try {
      const p = await Calendar.requestCalendarPermissionsAsync();
      if (p.status !== 'granted') return Alert.alert('İzin gerekli', 'Takvim izni verilmedi.');
      const calendars = await Calendar.getCalendarsAsync(Calendar.EntityTypes.EVENT);
      const target = calendars.find(c => c.allowsModifications) ;
      if (!target) return Alert.alert('Takvim bulunamadı', 'Düzenlenebilir bir takvim bulunamadı.');
      await Calendar.createEventAsync(target.id, { title: 'ULTRON deneme etkinliği', startDate: new Date(Date.now()+3600000), endDate: new Date(Date.now()+7200000), timeZone: 'Europe/Istanbul' });
      Alert.alert('Tamamlandı', 'Bir saat sonrası için deneme etkinliği oluşturuldu.');
    } catch { Alert.alert('Takvim', 'Etkinlik oluşturulamadı.'); }
  };
  const setupNotifications = async () => {
    const p = await Notifications.requestPermissionsAsync();
    Alert.alert('Bildirim izni', p.granted ? 'Bildirim izni etkin.' : 'Bildirim izni verilmedi.');
  };

  return <SafeAreaView style={s.root}>
    <StatusBar style="light" hidden />
    <View style={s.top}><View><Text style={s.kicker}>PERSONAL INTELLIGENCE SYSTEM · {ULTRON_PERSONALITY.shortName}</Text><Text style={s.logo}>ULTRON<Text style={{color:red}}>.</Text></Text></View><View style={s.status}><View style={s.dot}/><Text style={s.statusText}>{online ? 'ONLINE SEARCH' : 'NETWORK STANDBY'}</Text></View></View>
    <ScrollView contentContainerStyle={s.body}>
      {tab === 'CORE' && <>
        <View style={s.hero}>
          <Text style={s.overline}>SYSTEM ONLINE · ANDROID</Text>
          <View style={s.orb}><View style={s.orbInner}>{visual === 'FACE' ? <Text style={s.face}>◢ ◣</Text> : <Text style={s.core}>✦</Text>}<Text style={s.eye}>━━━━</Text></View></View>
          <Text style={s.heroTitle}>SİSTEM HAZIR</Text><Text style={s.sub}>Bekliyorum. Komutlarını açık ve net ver.</Text>
          <Pressable style={s.outline} onPress={() => setVisual(v => v === 'FACE' ? 'CORE' : 'FACE')}><Text style={s.outlineText}>GÖRÜNÜM: {visual === 'FACE' ? 'ROBOTİK YÜZ' : 'ENERJİ ÇEKİRDEĞİ'} · DEĞİŞTİR</Text></Pressable>
        </View>
        <View style={s.grid}><Action title="YOUTUBE" sub="Video ve arama" onPress={() => openApp('https://www.youtube.com','YouTube')}/><Action title="INSTAGRAM" sub="Uygulamayı aç" onPress={() => openApp('https://www.instagram.com','Instagram')}/><Action title="ARAMA" sub="Telefon uygulaması" onPress={dial}/><Action title="SMS" sub="Mesaj oluştur" onPress={sms}/><Action title="TAKVİM" sub="Deneme etkinliği ekle" onPress={addCalendar}/><Action title="BİLDİRİMLER" sub="İzinleri ayarla" onPress={setupNotifications}/></View>
      </>}
      {tab === 'CHAT' && <><Text style={s.section}>KONUŞMA ARAYÜZÜ</Text><Text style={s.sub}>İnternet araştırması · kaynak bağlantıları · sohbet geçmişi cihazda saklanır</Text><View style={s.chatBox}>{messages.length === 0 ? <Text style={s.sub}>Henüz konuşma yok.</Text> : messages.map(m => <View key={m.id} style={[s.bubble,m.role==='user'?s.userBubble:s.botBubble]}><Text style={s.role}>{m.role==='user'?'SEN':'ULTRON'}</Text><Text style={s.message}>{m.text}</Text></View>)}</View>{sources.length > 0 && <View style={s.sources}><Text style={s.role}>ARAŞTIRMA KAYNAKLARI</Text>{sources.map((source,index)=><Pressable key={source.url+index} onPress={()=>openApp(source.url,'Kaynak')}><Text style={s.sourceTitle}>{index+1}. [{source.provider}] {source.title}</Text><Text style={s.sourceUrl}>{source.url}</Text></Pressable>)}</View>}<TextInput value={prompt} onChangeText={setPrompt} placeholder="ULTRON'a bir komut ver..." placeholderTextColor={muted} style={s.input} multiline/><Pressable style={s.primary} onPress={send}><Text style={s.primaryText}>{busy?'İŞLENİYOR':'GÖNDER'}</Text></Pressable><Pressable style={s.outline} onPress={()=>setVoice(v=>!v)}><Text style={s.outlineText}>TÜRKÇE SESLENDİRME: {voice?'AÇIK':'KAPALI'}</Text></Pressable><Pressable style={s.outline} onPress={()=>setResearchEnabled(v=>!v)}><Text style={s.outlineText}>İNTERNET ARAŞTIRMASI: {researchEnabled?'AÇIK':'KAPALI'}</Text></Pressable></>}
      {tab === 'MEMORY' && <><Text style={s.section}>YEREL HAFIZA</Text><Text style={s.sub}>Sohbet kayıtları bu cihazdaki SQLite veritabanında tutulur.</Text><Text style={s.metric}>{messages.length}</Text><Text style={s.sub}>Yüklenen konuşma kaydı</Text><Action title="HAFIZA DURUMU" sub="SQLite cihaz içi kayıt etkin" onPress={()=>Alert.alert('Yerel hafıza','Konuşmalar bu cihazdaki ultron.db veritabanında saklanır.')}/></>}
      {tab === 'CONNECT' && <><Text style={s.section}>BAĞLANTILAR VE İZİNLER</Text><Text style={s.sub}>ULTRON'un kullanabileceği uygulamaları ve Android izinlerini buradan yönet.</Text><Action title="YOUTUBE" sub="Uygulamada veya tarayıcıda aç" onPress={()=>openApp('https://www.youtube.com','YouTube')}/><Action title="INSTAGRAM" sub="Uygulamada veya tarayıcıda aç" onPress={()=>openApp('https://www.instagram.com','Instagram')}/><Action title="MİKROFON İZNİ" sub="Sesli komutlar için Android izni iste" onPress={requestMicrophone}/><Action title="TAKVİM İZNİ" sub="Takvim erişimini iste ve test etkinliği oluştur" onPress={addCalendar}/><Action title="BİLDİRİM İZNİ" sub="Android bildirim iznini yönet" onPress={setupNotifications}/><Text style={s.note}>Not: Bir uygulamanın listede bulunması, onun özel verilerine erişim izni vermez. Her bağlantı Android'in sunduğu resmi paylaşım, bağlantı veya izin mekanizması üzerinden çalışır.</Text></>}
      {tab === 'SETTINGS' && <><Text style={s.section}>SİSTEM AYARLARI</Text><Action title="ROBOTİK YÜZ / ENERJİ ÇEKİRDEĞİ" sub="Ana ekran görünümünü değiştir" onPress={()=>setVisual(v=>v==='FACE'?'CORE':'FACE')}/><Action title="TÜRKÇE SES" sub="Sesli yanıtı aç / kapat" onPress={()=>setVoice(v=>!v)}/><Text style={s.note}>Kişilik: {ULTRON_PERSONALITY.description}{'\n\n'}İnternet: Önce genel web araması denenir; sonuç alınamazsa Wikipedia yedeği kullanılır. Arama sağlayıcısı zaman zaman erişimi kısıtlayabilir.{ '\n\n' }Arka plan: Android, sürekli mikrofon ve ekran erişimini açık kullanıcı izni ve görünür sistem göstergeleriyle sınırlar. Güvenlik: ULTRON yalnızca Android'in izin verdiği işlemleri yapar. Özel mesaj kutularını gizlice okuyamaz; hassas işlemler kullanıcı onayı gerektirir.</Text></>}
    </ScrollView>
    <View style={s.nav}>{[['CORE','ÇEKİRDEK'],['CHAT','SOHBET'],['MEMORY','HAFIZA'],['CONNECT','BAĞLANTI'],['SETTINGS','AYAR']].map(([id,label])=><Pressable key={id} onPress={()=>setTab(id)} style={s.navItem}><Text style={[s.navText,tab===id&&{color:red}]}>{label}</Text><View style={[s.navLine,tab===id&&{backgroundColor:red}]}/></Pressable>)}</View>
  </SafeAreaView>;
}
function Action({title,sub,onPress}:{title:string;sub:string;onPress:()=>void}) { return <Pressable onPress={onPress} style={s.action}><Text style={s.actionTitle}>{title}</Text><Text style={s.actionSub}>{sub}</Text></Pressable>; }
const s=StyleSheet.create({
 root:{flex:1,backgroundColor:'#090b0f'},top:{paddingHorizontal:22,paddingTop:12,paddingBottom:14,borderBottomWidth:1,borderColor:'#252a32',flexDirection:'row',justifyContent:'space-between',alignItems:'center'},kicker:{fontSize:9,letterSpacing:2,color:muted},logo:{fontSize:27,fontWeight:'900',letterSpacing:4,color:'#f0f1f3'},status:{flexDirection:'row',alignItems:'center',gap:7},dot:{width:6,height:6,borderRadius:6,backgroundColor:red},statusText:{fontSize:8,letterSpacing:1,color:muted},body:{padding:18,paddingBottom:30},hero:{alignItems:'center',paddingVertical:20,borderWidth:1,borderColor:'#292d35',backgroundColor:'#101319',borderRadius:18},overline:{fontSize:9,letterSpacing:2,color:red},orb:{width:210,height:210,borderRadius:110,borderWidth:1,borderColor:'#79232b',marginVertical:22,alignItems:'center',justifyContent:'center',backgroundColor:'#160e12'},orbInner:{width:170,height:170,borderRadius:90,borderWidth:2,borderColor:'#c32b35',alignItems:'center',justifyContent:'center',backgroundColor:'#211014'},face:{fontSize:44,color:'#cbd0d7',fontWeight:'900'},core:{fontSize:72,color:red},eye:{color:red,fontSize:20,letterSpacing:3,marginTop:10},heroTitle:{fontSize:18,color:'#f2f3f4',fontWeight:'800',letterSpacing:3},sub:{color:muted,fontSize:12,lineHeight:19,textAlign:'center',marginTop:8},outline:{borderColor:'#713039',borderWidth:1,padding:12,borderRadius:8,marginTop:16},outlineText:{color:'#f18b91',fontSize:10,letterSpacing:1,textAlign:'center'},grid:{flexDirection:'row',flexWrap:'wrap',gap:10,marginTop:14},action:{width:'48%',flexGrow:1,minHeight:82,backgroundColor:'#11151b',borderWidth:1,borderColor:'#292e37',borderRadius:10,padding:14,justifyContent:'center',marginBottom:2},actionTitle:{color:'#e8e9eb',fontWeight:'800',fontSize:11,letterSpacing:1},actionSub:{color:muted,fontSize:10,marginTop:6},section:{color:'#f1f2f4',fontSize:18,fontWeight:'800',letterSpacing:2,marginTop:8},chatBox:{minHeight:230,backgroundColor:'#101319',borderWidth:1,borderColor:'#292e37',borderRadius:12,padding:12,marginTop:18,gap:10},bubble:{padding:12,borderRadius:9,borderWidth:1,borderColor:'#303640'},userBubble:{backgroundColor:'#1a1418',alignSelf:'flex-end',maxWidth:'90%'},botBubble:{backgroundColor:'#111821',alignSelf:'flex-start',maxWidth:'95%'},role:{color:red,fontSize:9,letterSpacing:1,marginBottom:5},message:{color:'#e5e7eb',fontSize:13,lineHeight:19},input:{backgroundColor:'#12161d',borderColor:'#343943',borderWidth:1,borderRadius:9,color:'white',padding:13,minHeight:54,marginTop:12},primary:{backgroundColor:'#a91f2a',padding:15,borderRadius:8,alignItems:'center',marginTop:10},primaryText:{color:'white',fontWeight:'900',letterSpacing:2},metric:{color:red,fontSize:52,fontWeight:'900',marginTop:30},note:{color:muted,fontSize:11,lineHeight:18,marginTop:20},sources:{marginTop:12,padding:12,backgroundColor:'#101319',borderWidth:1,borderColor:'#292e37',borderRadius:9,gap:10},sourceTitle:{color:'#f0b0b4',fontSize:12,fontWeight:'700',marginTop:5},sourceUrl:{color:muted,fontSize:9,marginTop:3},nav:{flexDirection:'row',borderTopWidth:1,borderColor:'#292e37',backgroundColor:'#0c0f14',paddingBottom:8,paddingTop:12},navItem:{flex:1,alignItems:'center',gap:8},navText:{fontSize:8,letterSpacing:0.5,color:muted,fontWeight:'700'},navLine:{height:2,width:28,backgroundColor:'transparent'}
});
