import React, { useEffect, useState } from 'react';
import {
  View, Text, TextInput, Pressable, ScrollView, StyleSheet, Linking,
  Alert, Platform, KeyboardAvoidingView
} from 'react-native';
import { SafeAreaProvider, SafeAreaView, useSafeAreaInsets } from 'react-native-safe-area-context';
import * as Speech from 'expo-speech';
import * as Calendar from 'expo-calendar';
import * as Notifications from 'expo-notifications';
import * as SQLite from 'expo-sqlite';
import { readSettings, writeSettings } from './src/services/settings';
import { MODEL, getInstalledModelPath, downloadModel, loadLocalModel, askLocalModel, unloadLocalModel, deleteLocalModel } from './src/services/localModel';
import { StatusBar } from 'expo-status-bar';
import { searchWeb, type WebSource } from './src/services/webSearch';
import { ULTRON_PERSONALITY } from './src/config/personality';

type Message = { id: number; role: 'user' | 'assistant'; text: string };
type Tab = 'CORE' | 'CHAT' | 'APPS' | 'MEMORY' | 'SETTINGS';
const dbPromise = SQLite.openDatabaseAsync('ultron.db');
const red = '#ef3038';
const muted = '#9299a5';

async function initDb() {
  const db = await dbPromise;
  await db.execAsync('CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT NOT NULL, text TEXT NOT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP); CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP);');
}
async function loadMessages(): Promise<Message[]> {
  const db = await dbPromise;
  return db.getAllAsync<Message>('SELECT id, role, text FROM messages ORDER BY id DESC LIMIT 80');
}
async function saveMessage(role: Message['role'], text: string) {
  const db = await dbPromise;
  await db.runAsync('INSERT INTO messages (role, text) VALUES (?, ?)', role, text);
}
async function openExternal(url: string, label: string) {
  try {
    await Linking.openURL(url);
  } catch {
    Alert.alert(label, 'Bu bağlantı açılamadı. Uygulama cihazında yüklü olmayabilir veya bağlantı desteklenmiyor.', [
      { text: 'Tamam', style: 'cancel' },
      { text: 'Tarayıcıda dene', onPress: () => Linking.openURL(url).catch(() => Alert.alert('Bağlantı açılamadı', 'Tarayıcı da bağlantıyı açamadı.')) }
    ]);
  }
}
function AppShell() {
  const insets = useSafeAreaInsets();
  const [tab, setTab] = useState<Tab>('CORE');
  const [prompt, setPrompt] = useState('');
  const [messages, setMessages] = useState<Message[]>([]);
  const [busy, setBusy] = useState(false);
  const [voice, setVoice] = useState(true);
  const [visual, setVisual] = useState<'FACE' | 'CORE'>('FACE');
  const [sources, setSources] = useState<WebSource[]>([]);
  const [online, setOnline] = useState(false);
  const [notes, setNotes] = useState<{id:number;text:string}[]>([]);
  const [noteDraft, setNoteDraft] = useState('');
  const [permissions, setPermissions] = useState({ calendar: 'Kontrol edilmedi', notifications: 'Kontrol edilmedi' });
  const [settingsReady, setSettingsReady] = useState(false);
  const [modelInstalled, setModelInstalled] = useState(false);
  const [localModelReady, setLocalModelReady] = useState(false);
  const [modelBusy, setModelBusy] = useState(false);
  const [modelProgress, setModelProgress] = useState(0);
  const [modelStatus, setModelStatus] = useState('Model henüz indirilmedi.');

  useEffect(() => {
    readSettings().then(saved => {
      setOnline(saved.onlineResearch);
      setVoice(saved.voiceEnabled);
      setVisual(saved.visualMode);
    }).catch(() => {}).finally(() => setSettingsReady(true));
    getInstalledModelPath().then(path => {
      setModelInstalled(!!path);
      if (path) setModelStatus('Model cihazda hazır. Yüklemek için butona dokun.');
    }).catch(() => {});
  }, []);

  useEffect(() => {
    if (settingsReady) writeSettings({ onlineResearch: online, voiceEnabled: voice, visualMode: visual }).catch(() => {});
  }, [online, voice, visual, settingsReady]);

  useEffect(() => {
    initDb().then(async () => {
      const [history, db] = await Promise.all([loadMessages(), dbPromise]);
      setMessages(history);
      setNotes(await db.getAllAsync<{id:number;text:string}>('SELECT id, text FROM notes ORDER BY id DESC'));
    }).catch(() => Alert.alert('Veritabanı', 'Yerel hafıza başlatılamadı.'));
  }, []);

  const speak = (text: string) => {
    if (voice) Speech.speak(text, { language: 'tr-TR', rate: 0.92, pitch: 0.82 });
  };
  const send = async () => {
    const text = prompt.trim();
    if (!text || busy) return;
    setPrompt(''); setBusy(true); setSources([]);
    const user: Message = { id: Date.now(), role: 'user', text };
    setMessages(old => [user, ...old]);
    await saveMessage('user', text);
    const botId = Date.now() + 1;
    setMessages(old => [{ id: botId, role: 'assistant', text: 'ULTRON hazırlanıyor…' }, ...old]);
    let answer = '';
    try {
      let researchContext = '';
      if (online) {
        const results = await searchWeb(text);
        setSources(results);
        researchContext = results.map((item, i) => `[Kaynak ${i + 1}] ${item.title}\n${item.extract}\nURL: ${item.url}`).join('\n\n');
        if (!results.length) researchContext = 'Arama sağlayıcısı bu sorgu için sonuç döndürmedi.';
      }
      if (localModelReady) {
        const history = messages.slice(0, 8).reverse().map(m => ({ role: m.role, content: m.text })) as { role: 'user' | 'assistant'; content: string }[];
        const userContent = online
          ? `Kullanıcının sorusu: ${text}\n\nİnternet araştırma sonuçları:\n${researchContext}\n\nKaynakları ayır, yalnızca verilen sonuçlara dayan ve belirsizlikleri belirt.`
          : text;
        answer = await askLocalModel([
          { role: 'system', content: ULTRON_PERSONALITY.systemPrompt },
          ...history,
          { role: 'user', content: userContent },
        ], token => setMessages(old => old.map(m => m.id === botId
          ? { ...m, text: (m.text === 'ULTRON hazırlanıyor…' ? '' : m.text) + token } : m)));
      } else if (online) {
        answer = researchContext
          ? 'İnternet araştırması tamamlandı. Yerel yapay zekâ yüklenmediği için bulunan sonuçları doğrudan gösteriyorum:\n\n' + researchContext
          : 'Bu sorgu için kullanılabilir bir arama sonucu bulunamadı.';
      } else {
        answer = 'Yerel ULTRON modeli henüz yüklenmedi. Ayarlar > Yerel yapay zekâ bölümünden yaklaşık 542 MB modeli indirip yükle. Model yüklendikten sonra sohbet internet olmadan cihazında çalışır.';
      }
    } catch (error) {
      answer = error instanceof Error ? `İşlem tamamlanamadı: ${error.message}` : 'ULTRON şu anda yanıt oluşturamadı.';
    }
    setMessages(old => old.map(m => m.id === botId ? { id: botId, role: 'assistant', text: answer } : m));
    await saveMessage('assistant', answer);
    speak(answer);
    setBusy(false);
  };

  const installModel = async () => {
    if (modelBusy) return;
    setModelBusy(true); setModelProgress(0); setModelStatus('Model indiriliyor…');
    try {
      await downloadModel(setModelProgress);
      setModelInstalled(true); setModelStatus('Model indirildi. Şimdi cihazda yükleyebilirsin.');
      Alert.alert('İndirme tamamlandı', 'Qwen 3.5 0.8B modeli cihaza kaydedildi. Şimdi “Modeli belleğe yükle” seçeneğine dokun.');
    } catch (error) {
      setModelStatus(error instanceof Error ? error.message : 'Model indirilemedi.');
      Alert.alert('Model indirilemedi', error instanceof Error ? error.message : 'Bağlantını kontrol edip yeniden dene.');
    } finally { setModelBusy(false); }
  };
  const activateModel = async () => {
    if (modelBusy) return;
    setModelBusy(true); setModelStatus('Model belleğe yükleniyor…');
    try {
      await loadLocalModel(); setLocalModelReady(true);
      setModelStatus('ULTRON yerel zekâsı aktif. İnternet olmadan sohbet edebilirsin.');
      Alert.alert('ULTRON hazır', 'Yerel yapay zekâ modeli cihaz üzerinde çalışıyor.');
    } catch (error) {
      setModelStatus(error instanceof Error ? error.message : 'Model yüklenemedi.');
      Alert.alert('Model yüklenemedi', error instanceof Error ? error.message : 'Cihaz belleği yetersiz olabilir.');
    } finally { setModelBusy(false); }
  };
  const removeModel = () => Alert.alert('Modeli sil', 'Yaklaşık 542 MB model dosyası cihazdan silinecek.', [
    { text: 'Vazgeç', style: 'cancel' },
    { text: 'Sil', style: 'destructive', onPress: async () => {
      try { await deleteLocalModel(); setModelInstalled(false); setLocalModelReady(false); setModelStatus('Model silindi.'); }
      catch { Alert.alert('Hata', 'Model dosyası silinemedi.'); }
    }}
  ]);
  const addNote = async () => {
    const text = noteDraft.trim();
    if (!text) return;
    const db = await dbPromise;
    await db.runAsync('INSERT INTO notes (text) VALUES (?)', text);
    setNotes(await db.getAllAsync<{id:number;text:string}>('SELECT id, text FROM notes ORDER BY id DESC'));
    setNoteDraft('');
  };
  const deleteNote = async (id: number) => {
    const db = await dbPromise;
    await db.runAsync('DELETE FROM notes WHERE id = ?', id);
    setNotes(await db.getAllAsync<{id:number;text:string}>('SELECT id, text FROM notes ORDER BY id DESC'));
  };
  const clearMemory = () => Alert.alert('Hafızayı sil', 'Tüm sohbet geçmişi ve notlar bu cihazdan silinecek. Bu işlem geri alınamaz.', [
    { text: 'Vazgeç', style: 'cancel' },
    { text: 'Tümünü sil', style: 'destructive', onPress: async () => {
      const db = await dbPromise;
      await db.execAsync('DELETE FROM messages; DELETE FROM notes;');
      setMessages([]); setNotes([]);
    }}
  ]);
  const openYouTube = () => openExternal('https://www.youtube.com/', 'YouTube');
  const openInstagram = () => openExternal('https://www.instagram.com/', 'Instagram');
  const dial = () => Alert.alert('Telefon', 'Telefon uygulaması açılacak. Aramayı sen başlatırsın.', [
    { text: 'Vazgeç', style: 'cancel' }, { text: 'Telefonu aç', onPress: () => openExternal('tel:', 'Telefon') }
  ]);
  const sms = () => Alert.alert('Mesaj', 'Mesaj uygulaması açılacak. Mesajı kontrol edip sen gönderirsin.', [
    { text: 'Vazgeç', style: 'cancel' }, { text: 'Mesajları aç', onPress: () => openExternal('sms:', 'Mesajlar') }
  ]);
  const addCalendar = async () => {
    try {
      const p = await Calendar.requestCalendarPermissionsAsync();
      setPermissions(old => ({ ...old, calendar: p.granted ? 'İzin verildi' : 'İzin verilmedi' }));
      if (!p.granted) return Alert.alert('İzin gerekli', 'Takvim izni verilmedi.');
      const calendars = await Calendar.getCalendarsAsync(Calendar.EntityTypes.EVENT);
      const target = calendars.find(c => c.allowsModifications);
      if (!target) return Alert.alert('Takvim bulunamadı', 'Düzenlenebilir takvim bulunamadı.');
      await Calendar.createEventAsync(target.id, { title: 'ULTRON etkinliği', startDate: new Date(Date.now()+3600000), endDate: new Date(Date.now()+7200000), timeZone: 'Europe/Istanbul' });
      Alert.alert('Tamamlandı', 'Bir saat sonrası için takvim etkinliği oluşturuldu.');
    } catch { Alert.alert('Takvim', 'Etkinlik oluşturulamadı.'); }
  };
  const requestNotifications = async () => {
    const p = await Notifications.requestPermissionsAsync();
    setPermissions(old => ({ ...old, notifications: p.granted ? 'İzin verildi' : 'İzin verilmedi' }));
    Alert.alert('Bildirim izni', p.granted ? 'Bildirim izni etkin.' : 'Bildirim izni verilmedi.');
  };
  const testNotification = async () => {
    const p = await Notifications.getPermissionsAsync();
    if (!p.granted) return requestNotifications();
    await Notifications.scheduleNotificationAsync({ content: { title: 'ULTRON', body: 'Bildirim sistemi hazır.' }, trigger: { type: Notifications.SchedulableTriggerInputTypes.TIME_INTERVAL, seconds: 5 } });
    Alert.alert('Test planlandı', 'Beş saniye içinde yerel bildirim gelecek.');
  };

  return <SafeAreaView style={s.root} edges={['top','left','right','bottom']}>
    <StatusBar style="light" backgroundColor="#090b0f" />
    <View style={s.top}>
      <View style={{flex:1}}><Text style={s.kicker}>PERSONAL INTELLIGENCE SYSTEM</Text><Text style={s.logo}>ULTRON<Text style={{color:red}}>.</Text></Text></View>
      <View style={s.status}><View style={[s.dot,{backgroundColor:online?'#55d68b':red}]}/><Text style={s.statusText}>{online?'ONLINE RESEARCH':localModelReady?'LOCAL AI READY':'LOCAL MODE'}</Text></View>
    </View>
    <KeyboardAvoidingView style={{flex:1}} behavior={Platform.OS==='ios'?'padding':undefined} keyboardVerticalOffset={8}>
      <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={[s.body,{paddingBottom:24+insets.bottom}]}>
        {tab === 'CORE' && <>
          <View style={s.hero}>
            <Text style={s.overline}>SYSTEM READY · ANDROID</Text>
            <View style={s.orb}><View style={s.orbInner}>{visual === 'FACE' ? <><Text style={s.face}>◢ ◣</Text><Text style={s.eye}>━━━━</Text></> : <><Text style={s.core}>✦</Text><Text style={s.eye}>ENERGY CORE</Text></>}</View></View>
            <Text style={s.heroTitle}>SİSTEM HAZIR</Text><Text style={s.sub}>Komut bekleniyor. Sohbet veya uygulama bağlantılarına geç.</Text>
            <Pressable style={s.outline} onPress={() => setVisual(v => v === 'FACE' ? 'CORE' : 'FACE')}><Text style={s.outlineText}>GÖRÜNÜM: {visual === 'FACE' ? 'ULTRON YÜZÜ' : 'ENERJİ ÇEKİRDEĞİ'} · DEĞİŞTİR</Text></Pressable>
          </View>
          <View style={s.grid}>
            <Action title="YOUTUBE" sub="Uygulamada veya webde aç" onPress={openYouTube}/>
            <Action title="INSTAGRAM" sub="Uygulamada veya webde aç" onPress={openInstagram}/>
            <Action title="ARAMA" sub="Telefon arama ekranı" onPress={dial}/>
            <Action title="SMS" sub="Mesaj oluştur" onPress={sms}/>
            <Action title="TAKVİM" sub="İzin iste ve örnek etkinlik ekle" onPress={addCalendar}/>
            <Action title="BAĞLANTILAR" sub="Uygulama ve izin yönetimi" onPress={()=>setTab('APPS')}/>
          </View>
          <View style={s.infoCard}><Text style={s.role}>ÇALIŞMA MODU</Text><Text style={s.message}>İnternet araştırması: {online?'Açık':'Kapalı'} · Yerel model: {localModelReady?'Aktif':'Kurulmadı'} · Sohbet ve not hafızası: Cihazda SQLite</Text><Pressable onPress={()=>setTab('CHAT')}><Text style={s.link}>SOHBETE GEÇ →</Text></Pressable></View>
        </>}
        {tab === 'CHAT' && <>
          <Text style={s.section}>ULTRON İLETİŞİMİ</Text>
          <Text style={s.sub}>ULTRON kişilik profili ve kaynaklı internet araştırması.</Text>
          <Pressable style={[s.modeButton,online&&s.modeActive]} onPress={()=>setOnline(v=>!v)}><Text style={s.outlineText}>İNTERNET ARAŞTIRMASI: {online?'AÇIK':'KAPALI'} · DEĞİŞTİR</Text></Pressable>
          <View style={s.modeNote}><Text style={s.noteText}>{online?'Sorular DuckDuckGo ve gerektiğinde Wikipedia üzerinden aranır. İnternet bağlantısı gerekir.':'Çevrimdışı arayüz ve geçmiş kullanılabilir; yerel LLM henüz entegre edilmedi.'}</Text></View>
          <View style={s.chatBox}>{messages.length===0?<Text style={s.sub}>Henüz konuşma yok.</Text>:messages.map(m=><View key={m.id} style={[s.bubble,m.role==='user'?s.userBubble:s.botBubble]}><Text style={s.role}>{m.role==='user'?'SEN':'ULTRON'}</Text><Text style={s.message}>{m.text}</Text></View>)}</View>
          {sources.length>0&&<View style={s.sources}><Text style={s.role}>ARAŞTIRMA KAYNAKLARI</Text>{sources.map((source,i)=><Pressable key={source.url+i} onPress={()=>openExternal(source.url,'Kaynak')}><Text style={s.sourceTitle}>{i+1}. {source.title}</Text><Text style={s.sourceUrl}>{source.url}</Text></Pressable>)}</View>}
          <TextInput value={prompt} onChangeText={setPrompt} placeholder="ULTRON'a mesaj yaz..." placeholderTextColor={muted} style={s.input} multiline/>
          <Pressable style={s.primary} onPress={send} disabled={busy}><Text style={s.primaryText}>{busy?'ARAŞTIRILIYOR…':'GÖNDER'}</Text></Pressable>
          <Pressable style={s.outline} onPress={()=>setVoice(v=>!v)}><Text style={s.outlineText}>ANDROID TÜRKÇE SESLENDİRME: {voice?'AÇIK':'KAPALI'}</Text></Pressable>
        </>}
        {tab === 'APPS' && <>
          <Text style={s.section}>UYGULAMALAR & İZİNLER</Text>
          <Text style={s.sub}>ULTRON yalnızca Android'in izin verdiği bağlantıları açar. Uygulama açma, özel içeriğe erişim izni anlamına gelmez.</Text>
          <Text style={s.groupTitle}>UYGULAMA KISAYOLLARI</Text>
          <Action title="YOUTUBE" sub="Varsayılan uygulama veya tarayıcı" onPress={openYouTube}/>
          <Action title="INSTAGRAM" sub="Varsayılan uygulama veya tarayıcı" onPress={openInstagram}/>
          <Action title="TELEFON" sub="Arama ekranını kullanıcı onayıyla aç" onPress={dial}/>
          <Action title="MESAJLAR" sub="SMS uygulamasını aç; gönderim sende" onPress={sms}/>
          <Text style={s.groupTitle}>SİSTEM İZİNLERİ</Text>
          <Action title="TAKVİM İZNİ" sub="Etkinlik eklemek için izin iste" onPress={addCalendar}/>
          <Action title="BİLDİRİM İZNİ" sub={permissions.notifications} onPress={requestNotifications}/>
          <Action title="BİLDİRİM TESTİ" sub="Beş saniye sonra örnek bildirim" onPress={testNotification}/>
          <View style={s.modeNote}><Text style={s.noteText}>Mikrofonla konuşma, uygulama listesini tarama ve ekran paylaşımı henüz etkin değil. Bu özellikler için ayrıca native Android entegrasyonu ve görünür kullanıcı izni gerekiyor.</Text></View>
        </>}
        {tab === 'MEMORY' && <>
          <Text style={s.section}>CİHAZDA KALICI HAFIZA</Text>
          <Text style={s.sub}>Konuşmalar ve notlar SQLite veritabanında yerel olarak saklanır.</Text>
          <View style={s.metricRow}><Metric label="MESAJ" value={String(messages.length)}/><Metric label="NOT" value={String(notes.length)}/></View>
          <Text style={s.groupTitle}>NOT EKLE</Text>
          <TextInput value={noteDraft} onChangeText={setNoteDraft} placeholder="Hatırlamak istediğin bilgiyi yaz..." placeholderTextColor={muted} style={s.input}/>
          <Pressable style={s.primary} onPress={addNote}><Text style={s.primaryText}>NOTU KAYDET</Text></Pressable>
          <Text style={s.groupTitle}>KAYITLI NOTLAR</Text>
          {notes.map(n=><View key={n.id} style={s.noteCard}><Text style={s.message}>{n.text}</Text><Pressable onPress={()=>deleteNote(n.id)}><Text style={s.delete}>SİL</Text></Pressable></View>)}
          <Pressable style={s.dangerButton} onPress={clearMemory}><Text style={s.outlineText}>TÜM SOHBET VE NOT HAFIZASINI SİL</Text></Pressable>
        </>}
        {tab === 'SETTINGS' && <>
          <Text style={s.section}>SİSTEM AYARLARI</Text>
          <Action title="ULTRON YÜZÜ / ENERJİ ÇEKİRDEĞİ" sub="Ana ekran görünümünü değiştir" onPress={()=>setVisual(v=>v==='FACE'?'CORE':'FACE')}/>
          <Action title="TÜRKÇE SESLENDİRME" sub={voice?'Ses açık':'Ses kapalı'} onPress={()=>setVoice(v=>!v)}/>
          <Action title="İNTERNET ARAŞTIRMASI" sub={online?'Açık':'Kapalı'} onPress={()=>setOnline(v=>!v)}/>
          <Text style={s.groupTitle}>YEREL YAPAY ZEKÂ · CİHAZ ÜZERİNDE</Text>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>{MODEL.name}</Text>
            <Text style={s.actionSub}>Parametre: {MODEL.parameters} · İndirme: {MODEL.sizeLabel} · Tahmini çalışma belleği: 1.2–2 GB · Çalışma: çevrimdışı</Text>
            <Text style={s.noteText2}>{modelStatus}</Text>
            {modelBusy && <Text style={s.noteText2}>{modelProgress > 0 ? `İndirme: ${Math.round(modelProgress*100)}%` : 'Hazırlanıyor…'}</Text>}
          </View>
          {!modelInstalled && <Pressable style={s.primary} onPress={installModel} disabled={modelBusy}><Text style={s.primaryText}>{modelBusy?'İNDİRİLİYOR…':'QWEN MODELİNİ İNDİR · 542 MB'}</Text></Pressable>}
          {modelInstalled && !localModelReady && <Pressable style={s.primary} onPress={activateModel} disabled={modelBusy}><Text style={s.primaryText}>{modelBusy?'YÜKLENİYOR…':'MODELİ BELLEĞE YÜKLE'}</Text></Pressable>}
          {localModelReady && <View style={s.modeNote}><Text style={s.role}>YEREL MOTOR AKTİF</Text><Text style={s.message}>Yanıtlar telefonunda üretiliyor. İnternet araştırması kapalıyken bağlantı gerekmez.</Text><Pressable onPress={async()=>{await unloadLocalModel();setLocalModelReady(false);setModelStatus('Model bellekten çıkarıldı.');}}><Text style={s.delete}>MODELİ BELLEKTEN ÇIKAR</Text></Pressable></View>}
          {modelInstalled && <Pressable style={s.dangerButton} onPress={removeModel}><Text style={s.outlineText}>MODEL DOSYASINI SİL</Text></Pressable>}
          <Text style={s.noteText}>{ULTRON_PERSONALITY.description}{'\n\n'}İnternet araştırması, görünüm ve ses tercihleri otomatik kaydedilir. Model indirildikten sonra uçak modunda da çalışabilir. Whisper tabanlı çevrimdışı ses tanıma bu aşamada henüz eklenmedi. Uygulama ekranı arka planda gizlice izlemez.</Text>
        </>}
      </ScrollView>
    </KeyboardAvoidingView>
    <View style={[s.nav,{paddingBottom:Math.max(insets.bottom,8)}]}>
      {([['CORE','ÇEKİRDEK'],['CHAT','SOHBET'],['APPS','BAĞLANTILAR'],['MEMORY','HAFIZA'],['SETTINGS','AYAR']] as [Tab,string][]).map(([id,label])=><Pressable key={id} onPress={()=>setTab(id)} style={s.navItem}><Text style={[s.navText,tab===id&&{color:red}]}>{label}</Text><View style={[s.navLine,tab===id&&{backgroundColor:red}]}/></Pressable>)}
    </View>
  </SafeAreaView>;
}
export default function App() { return <SafeAreaProvider><AppShell/></SafeAreaProvider>; }
function Action({title,sub,onPress}:{title:string;sub:string;onPress:()=>void}) { return <Pressable onPress={onPress} style={s.action}><Text style={s.actionTitle}>{title}</Text><Text style={s.actionSub}>{sub}</Text></Pressable>; }
function Metric({label,value}:{label:string;value:string}) { return <View style={s.metric}><Text style={s.metricValue}>{value}</Text><Text style={s.metricLabel}>{label}</Text></View>; }
const s=StyleSheet.create({
 root:{flex:1,backgroundColor:'#090b0f'},top:{paddingHorizontal:20,paddingTop:10,paddingBottom:12,borderBottomWidth:1,borderColor:'#252a32',flexDirection:'row',justifyContent:'space-between',alignItems:'center'},kicker:{fontSize:9,letterSpacing:2,color:muted},logo:{fontSize:27,fontWeight:'900',letterSpacing:4,color:'#f0f1f3'},status:{flexDirection:'row',alignItems:'center',gap:7},dot:{width:7,height:7,borderRadius:7,backgroundColor:red},statusText:{fontSize:8,letterSpacing:1,color:muted},body:{padding:16,gap:12},hero:{alignItems:'center',paddingVertical:18,paddingHorizontal:14,borderWidth:1,borderColor:'#292d35',backgroundColor:'#101319',borderRadius:18},overline:{fontSize:9,letterSpacing:2,color:red},orb:{width:196,height:196,borderRadius:100,borderWidth:1,borderColor:'#79232b',marginVertical:18,alignItems:'center',justifyContent:'center',backgroundColor:'#160e12'},orbInner:{width:158,height:158,borderRadius:80,borderWidth:2,borderColor:'#c32b35',alignItems:'center',justifyContent:'center',backgroundColor:'#211014'},face:{fontSize:43,color:'#cbd0d7',fontWeight:'900'},core:{fontSize:70,color:red},eye:{color:red,fontSize:13,letterSpacing:2,marginTop:8},heroTitle:{fontSize:18,color:'#f2f3f4',fontWeight:'800',letterSpacing:3},sub:{color:muted,fontSize:12,lineHeight:19,textAlign:'center',marginTop:6,marginBottom:4},outline:{borderColor:'#713039',borderWidth:1,padding:12,borderRadius:8,marginTop:12},outlineText:{color:'#f18b91',fontSize:10,letterSpacing:1,textAlign:'center'},grid:{flexDirection:'row',flexWrap:'wrap',gap:10,marginTop:4},action:{width:'47%',flexGrow:1,minHeight:76,backgroundColor:'#11151b',borderWidth:1,borderColor:'#292e37',borderRadius:10,padding:13,justifyContent:'center'},actionTitle:{color:'#e8e9eb',fontWeight:'800',fontSize:11,letterSpacing:1},actionSub:{color:muted,fontSize:10,marginTop:6,lineHeight:15},section:{color:'#f1f2f4',fontSize:18,fontWeight:'800',letterSpacing:2,marginTop:6},groupTitle:{color:'#f18b91',fontSize:10,fontWeight:'800',letterSpacing:1.5,marginTop:18,marginBottom:4},chatBox:{minHeight:170,backgroundColor:'#101319',borderWidth:1,borderColor:'#292e37',borderRadius:12,padding:10,gap:10,marginTop:12},bubble:{padding:11,borderRadius:9,borderWidth:1,borderColor:'#303640'},userBubble:{backgroundColor:'#1a1418',alignSelf:'flex-end',maxWidth:'92%'},botBubble:{backgroundColor:'#111821',alignSelf:'flex-start',maxWidth:'96%'},role:{color:red,fontSize:9,letterSpacing:1,marginBottom:5},message:{color:'#e5e7eb',fontSize:12,lineHeight:18},input:{backgroundColor:'#12161d',borderColor:'#343943',borderWidth:1,borderRadius:9,color:'white',padding:12,minHeight:48,marginTop:10},primary:{backgroundColor:'#a91f2a',padding:14,borderRadius:8,alignItems:'center',marginTop:8},primaryText:{color:'white',fontWeight:'900',letterSpacing:2},metricRow:{flexDirection:'row',gap:10,marginTop:14},metric:{flex:1,backgroundColor:'#11151b',padding:14,borderRadius:10,borderWidth:1,borderColor:'#292e37'},metricValue:{color:red,fontSize:28,fontWeight:'900'},metricLabel:{color:muted,fontSize:9,letterSpacing:1,marginTop:4},noteCard:{backgroundColor:'#11151b',padding:12,borderRadius:9,borderWidth:1,borderColor:'#292e37',marginTop:7,flexDirection:'row',alignItems:'center',gap:8},delete:{color:'#f18b91',fontSize:9,fontWeight:'800'},dangerButton:{borderWidth:1,borderColor:'#713039',padding:12,borderRadius:8,marginTop:20},noteText:{color:muted,fontSize:11,lineHeight:19,marginTop:16},sources:{marginTop:12,padding:12,backgroundColor:'#101319',borderWidth:1,borderColor:'#292e37',borderRadius:9,gap:10},sourceTitle:{color:'#f0b0b4',fontSize:12,fontWeight:'700',marginTop:5},sourceUrl:{color:muted,fontSize:9,marginTop:3},nav:{flexDirection:'row',borderTopWidth:1,borderColor:'#292e37',backgroundColor:'#0c0f14',paddingTop:10},navItem:{flex:1,alignItems:'center',gap:7,paddingHorizontal:2},navText:{fontSize:8,letterSpacing:0.6,color:muted,fontWeight:'700'},navLine:{height:2,width:24,backgroundColor:'transparent'},infoCard:{backgroundColor:'#11151b',padding:14,borderRadius:10,borderWidth:1,borderColor:'#292e37',marginTop:8},link:{color:'#f18b91',fontSize:10,fontWeight:'800',marginTop:10},modeButton:{borderWidth:1,borderColor:'#713039',borderRadius:8,padding:11,marginTop:12,alignItems:'center'},modeActive:{backgroundColor:'#251217'},modeNote:{backgroundColor:'#11151b',borderWidth:1,borderColor:'#292e37',borderRadius:9,padding:12,marginTop:8},noteText2:{color:muted,fontSize:11,lineHeight:18}
});
