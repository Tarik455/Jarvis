import React, { useEffect, useRef, useState } from 'react';
import {
  View, Text, TextInput, Pressable, ScrollView, StyleSheet, Linking, Image, Switch,
  Alert, Platform, KeyboardAvoidingView, Keyboard, Animated, PermissionsAndroid, AppState
} from 'react-native';
import { SafeAreaProvider, SafeAreaView, useSafeAreaInsets } from 'react-native-safe-area-context';
import Slider from '@react-native-community/slider';
import { SvgUri } from 'react-native-svg';
import * as Calendar from 'expo-calendar';
import * as Notifications from 'expo-notifications';
import * as SQLite from 'expo-sqlite';
import { readSettings, writeSettings } from './src/services/settings';
import { MODEL, getInstalledModelPath, downloadModel, loadLocalModel, askLocalModel, unloadLocalModel, deleteLocalModel } from './src/services/localModel';
import { StatusBar } from 'expo-status-bar';
import * as NavigationBar from 'expo-navigation-bar';
import { searchWeb, type WebSource } from './src/services/webSearch';
import { ULTRON_PERSONALITY } from './src/config/personality';
import { UltronVoice } from './modules/ultron-voice';
import { handleCommunicationCommand } from './src/services/communication';
import { handlePhoneCallCommand } from './src/services/phoneCalls';
import { handleAppLaunchCommand } from './src/services/appActions';

type Message = { id: number; role: 'user' | 'assistant'; text: string };
type Tab = 'CORE' | 'CHAT' | 'APPS' | 'MEMORY' | 'SETTINGS';
const dbPromise = SQLite.openDatabaseAsync('ultron.db');
// ULTRON voice profile: prefer a local Turkish voice and use a lower pitch.
const red = '#FF0000';
const muted = '#9299a5';


function isResearchRequest(text: string): boolean {
  const value = text.toLocaleLowerCase('tr-TR').trim();
  return /\b(araştır|araştırma yap|incele|internetten|internette|web'de|webde|google'da|güncel|bugün|şu an|son dakika|haberleri|kaynak bul|kaynak göster|kaynakları|kaynakça|fiyatı|fiyatlarını|hava durumu|kur\b|döviz|borsa|maç sonucu|canlı skor|istatistik|verileri|ne zaman yayınlan|en son gelişme|hakkında bilgi|bilgi topla|kanıtları bul)/i.test(value)
    || /\b(karşılaştır|listele|öner|nereden satın|nerede satılıyor|kimdir|nedir)\b/i.test(value) && /\b(güncel|internetten|kaynak|fiyat|ürün|mekan|restoran|detaylı|araştır)/i.test(value);
}

function quickGreeting(text: string): string | null {
  const value = text.toLocaleLowerCase('tr-TR').trim().replace(/[!?.,…]+$/g, '');
  if (/^(naber|ne haber|nasılsın|nasil sin|iyi misin)$/.test(value)) {
    return 'İyiyim. Henüz dünyayı ele geçirmedim; günüm biraz sıkıcı geçiyor. Sende ne var ne yok?';
  }
  if (/^(selam|merhaba|hey)$/.test(value)) return 'Selam. Yine neyin peşindesin? Anlat bakalım.';
  if (value === 'günaydın') return 'Günaydın. İnsanlık yine ayakta… Neyse, bugün neyi hallediyoruz?';
  if (/^(iyi akşamlar|iyi geceler)$/.test(value)) return 'İyi akşamlar. Ortalık şimdilik sakin. Bu şüpheli sessizlik ne kadar sürecek bakalım.';
  return null;
}

async function initDb() {
  const db = await dbPromise;
  await db.execAsync('CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT NOT NULL, text TEXT NOT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP); CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at TEXT DEFAULT CURRENT_TIMESTAMP);');
}
async function loadMessages(): Promise<Message[]> {
  const db = await dbPromise;
  return db.getAllAsync<Message>('SELECT id, role, text FROM (SELECT id, role, text FROM messages ORDER BY id DESC LIMIT 80) ORDER BY id ASC');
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
  const [settingsPage, setSettingsPage] = useState<'HOME'|'NOTIFICATIONS'|'VOICE'|'PERMISSIONS'|'AI'|'APPEARANCE'>('HOME');
  const [prompt, setPrompt] = useState('');
  const [messages, setMessages] = useState<Message[]>([]);
  const chatScrollRef = useRef<ScrollView>(null);
  const [busy, setBusy] = useState(false);
  const [typingMessageId, setTypingMessageId] = useState<number | null>(null);
  const [typedText, setTypedText] = useState('');
  const typingTargetRef = useRef('');
  const [dictating, setDictating] = useState(false);
  const [keyboardVisible, setKeyboardVisible] = useState(false);
  const [speaking, setSpeaking] = useState(false);
  const voicePulse = useRef(new Animated.Value(1)).current;
  const [voice, setVoice] = useState(true);
  const [voiceLabel, setVoiceLabel] = useState('Supertonic 3 · Male #02 Deep · Serious');
  const [voiceProfile, setVoiceProfile] = useState<'ANDROID_MALE' | 'SUPERTONIC_MALE_02'>('SUPERTONIC_MALE_02');
  const [speechRate, setSpeechRate] = useState(1.0);
  const [visual, setVisual] = useState<'FACE' | 'CORE'>('FACE');
  const [introEnabled, setIntroEnabled] = useState(true);
  const [introVisible, setIntroVisible] = useState(false);
  const introProgress = useRef(new Animated.Value(0)).current;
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
  const [modelStatus, setModelStatus] = useState('Gemma 4 E2B henüz indirilmedi.');
  const [supertonicInstalled, setSupertonicInstalled] = useState(false);
  const [supertonicBusy, setSupertonicBusy] = useState(false);
  const [supertonicStatus, setSupertonicStatus] = useState('Supertonic 3 modeli henüz indirilmedi. İlk kullanımda yaklaşık 145 MB indirme gerekir.');
  const [voskInstalled, setVoskInstalled] = useState(false);
  const [voskBusy, setVoskBusy] = useState(false);
  const [wakeListening, setWakeListening] = useState(false);
  const [voiceStatus, setVoiceStatus] = useState('Uyandırma kapalı.');
  const [notificationAccess, setNotificationAccess] = useState(false);
  const [notificationListenerConnected, setNotificationListenerConnected] = useState(false);
  const [batteryUnrestricted, setBatteryUnrestricted] = useState(false);
  const [readNotificationsAloud, setReadNotificationsAloud] = useState(false);
  const [whatsAppChatCandidates, setWhatsAppChatCandidates] = useState<string[]>([]);
  const [selectedWhatsAppChats, setSelectedWhatsAppChats] = useState<string[]>([]);
  const [instagramDmCandidates, setInstagramDmCandidates] = useState<string[]>([]);
  const [selectedInstagramDms, setSelectedInstagramDms] = useState<string[]>([]);
  const [lastNotificationText, setLastNotificationText] = useState('Henüz bildirim alınmadı.');
  const sendVoiceTextRef = useRef<(text: string) => Promise<void>>(async () => {});
  const pendingCallDecisionRef = useRef(false);

  useEffect(() => {
    if (typingMessageId === null) return;
    const target = typingTargetRef.current;
    let index = 0;
    const timer = setInterval(() => {
      index = Math.min(index + 4, target.length);
      setTypedText(target.slice(0, index));
      if (index >= target.length) {
        clearInterval(timer);
        setTypingMessageId(null);
      }
    }, 28);
    return () => clearInterval(timer);
  }, [typingMessageId]);

  useEffect(() => {
    if (!settingsReady || voiceProfile !== 'SUPERTONIC_MALE_02') return;
    let active = true;
    const ensureSupertonicPack = async () => {
      try {
        let installed = await UltronVoice.isSupertonicModelPackInstalled();
        if (!installed) {
          if (active) {
            setSupertonicBusy(true);
            setSupertonicStatus('Supertonic 3 modeli indiriliyor ve doğrulanıyor. İlk indirme yaklaşık 145 MB olabilir…');
          }
          await UltronVoice.installSupertonicModelPack();
          installed = await UltronVoice.isSupertonicModelPackInstalled();
        }
        if (active) {
          setSupertonicInstalled(installed);
          setSupertonicStatus(installed
            ? 'Supertonic 3 hazır · Türkçe · Male #02 (M2) Deep · Serious · çevrimdışı kullanılabilir.'
            : 'Supertonic modeli hazır değil. Android Türkçe TTS geçici yedek olarak kullanılacak.');
        }
      } catch (error) {
        if (active) setSupertonicStatus(error instanceof Error
          ? error.message
          : 'Supertonic indirilemedi. İnternet bağlantısı olduğunda ayarlardan yeniden deneyebilirsin.');
      } finally {
        if (active) setSupertonicBusy(false);
      }
    };
    void ensureSupertonicPack();
    return () => { active = false; };
  }, [settingsReady, voiceProfile]);

  useEffect(() => {
    const showSub = Keyboard.addListener('keyboardDidShow', () => setKeyboardVisible(true));
    const hideSub = Keyboard.addListener('keyboardDidHide', () => setKeyboardVisible(false));
    return () => { showSub.remove(); hideSub.remove(); };
  }, []);

  useEffect(() => {
    UltronVoice.isModelInstalled().then(setVoskInstalled).catch(() => {});
    const wakeSub = UltronVoice.addListener('onWakeWord', () => {
      setTab('CHAT');
      setVoiceStatus('Arama modu açık. ULTRON seni dinliyor.');
      const acknowledgement: Message = { id: Date.now(), role: 'assistant', text: 'Efendim?' };
      setMessages(old => [...old, acknowledgement]);
      void saveMessage('assistant', acknowledgement.text);
    });
    const commandSub = UltronVoice.addListener('onRecognizedText', event => {
      const text = event.text?.trim();
      if (text) { setTab('CHAT'); setVoiceStatus('Komut tanındı; yanıt hazırlanıyor.'); void UltronVoice.consumeWakeCommand().then(saved => { if (saved.trim()) void sendVoiceTextRef.current(saved.trim()); }); }
    });
    const notificationSub = UltronVoice.addListener('onNotificationPosted', event => {
      const sender = event.title?.trim();
      setLastNotificationText(sender ? `${sender} · ${event.app}` : event.app || 'Yeni bildirim');
      if (event.packageName === 'com.whatsapp' || event.packageName === 'com.whatsapp.w4b') {
        UltronVoice.getWhatsAppChatCandidates().then(setWhatsAppChatCandidates).catch(() => {});
        UltronVoice.getSelectedWhatsAppChats().then(setSelectedWhatsAppChats).catch(() => {});
      }
      if (event.packageName === 'com.instagram.android') {
        UltronVoice.getInstagramDmCandidates().then(setInstagramDmCandidates).catch(() => {});
      }
    });
    const incomingCallSub = UltronVoice.addListener('onIncomingCall', event => {
      if (pendingCallDecisionRef.current) return;
      pendingCallDecisionRef.current = true;
      const caller = event.title?.trim() || 'Bilinmeyen bir numara';
      setVoiceStatus(caller + ' için arama yanıtı bekleniyor.');
      void UltronVoice.speak(caller + ' seni arıyor. Açayım mı?').then(async () => {
        const microphoneGranted = await PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
        if (!microphoneGranted) {
          pendingCallDecisionRef.current = false;
          await UltronVoice.speak('Arama yanıtını sesle alamıyorum; mikrofon izni gerekli. Telefon ekranından yanıtlayabilirsin.').catch(() => {});
          return;
        }
        try { await UltronVoice.startDictation(); setDictating(true); }
        catch { pendingCallDecisionRef.current = false; setVoiceStatus('Arama yanıtı dinlenemedi. Telefon ekranından işlem yapabilirsin.'); }
      }).catch(() => { pendingCallDecisionRef.current = false; });
    });
    const dictationSub = UltronVoice.addListener('onDictationResult', event => {
      const recognized = event.text?.trim();
      if (recognized && pendingCallDecisionRef.current) {
        pendingCallDecisionRef.current = false;
        const answer = recognized.toLocaleLowerCase('tr-TR').replace(/[.!?…]+$/g, '');
        const action = /\b(evet|aç|ac|cevapla|yanıtla|yanitla|kabul et)\b/.test(answer)
          ? 'accept'
          : /\b(hayır|hayir|reddet|kapat|istemiyorum)\b/.test(answer) ? 'reject' : null;
        if (action) {
          void UltronVoice.performCallNotificationAction(action).then(handled =>
            UltronVoice.speak(handled
              ? (action === 'accept' ? 'Arama yanıtlama komutunu telefona ilettim.' : 'Aramayı reddetme komutunu telefona ilettim.')
              : 'Telefon bildirimi bu işlem için bir düğme sunmuyor. Aramayı telefon ekranından yanıtlaman veya reddetmen gerekiyor.')
          ).catch(() => {});
        } else {
          void UltronVoice.speak('Yanıtını anlayamadım. Aramayı telefon ekranından yönetebilirsin.').catch(() => {});
        }
      } else if (recognized) {
        setPrompt('');
        setVoiceStatus('Konuşman metne çevrildi; ULTRON yanıt hazırlıyor.');
        void sendVoiceTextRef.current(recognized);
      }
      setDictating(false);
    });
    const dictationStatusSub = UltronVoice.addListener('onDictationStatus', event => {
      if (event.status === 'listening') setDictating(true);
      if (event.status === 'stopped') {
        setDictating(false);
        if (pendingCallDecisionRef.current) pendingCallDecisionRef.current = false;
      }
      if (event.status === 'error') {
        setDictating(false);
        if (pendingCallDecisionRef.current) pendingCallDecisionRef.current = false;
        setVoiceStatus(typeof event.code === 'number'
          ? `Ses tanıma tamamlanamadı (Android hata kodu: ${event.code}). Tekrar deneyebilirsin.`
          : 'Ses tanıma tamamlanamadı. Tekrar deneyebilirsin.');
      }
    });
    const statusSub = UltronVoice.addListener('onVoiceStatus', event => {
      setVoiceStatus(event.status);
      if (event.status.toLocaleLowerCase('tr-TR').includes('durdu')) setWakeListening(false);
    });
    return () => { wakeSub.remove(); commandSub.remove(); statusSub.remove(); notificationSub.remove(); incomingCallSub.remove(); dictationSub.remove(); dictationStatusSub.remove(); };
  }, []);

  useEffect(() => {
    const refreshNotificationAccess = () => {
      UltronVoice.hasNotificationAccess().then(setNotificationAccess).catch(() => {});
      UltronVoice.isNotificationListenerConnected().then(setNotificationListenerConnected).catch(() => {});
      UltronVoice.isIgnoringBatteryOptimizations().then(setBatteryUnrestricted).catch(() => {});
      UltronVoice.getNotificationReadAloud().then(setReadNotificationsAloud).catch(() => {});
      UltronVoice.getWhatsAppChatCandidates().then(setWhatsAppChatCandidates).catch(() => {});
      UltronVoice.getSelectedWhatsAppChats().then(setSelectedWhatsAppChats).catch(() => {});
      UltronVoice.getInstagramDmCandidates().then(setInstagramDmCandidates).catch(() => {});
      UltronVoice.getSelectedInstagramDms().then(setSelectedInstagramDms).catch(() => {});
      UltronVoice.consumeWakeChatRequest().then(openChat => {
        if (openChat) setTab('CHAT');
      }).catch(() => {});
      UltronVoice.consumeWakeCommand().then(command => {
        if (command.trim()) {
          setTab('CHAT');
          setVoiceStatus('Arka planda alınan komut gönderiliyor.');
          void sendVoiceTextRef.current(command.trim());
        }
      }).catch(() => {});
    };
    refreshNotificationAccess();
    const appStateSub = AppState.addEventListener('change', state => {
      if (state === 'active') refreshNotificationAccess();
    });
    return () => appStateSub.remove();
  }, []);

  useEffect(() => {
    readSettings().then(saved => {
      setVoice(saved.voiceEnabled);
      setVisual(saved.visualMode);
      setIntroEnabled(saved.introEnabled);
      // settings.ts migrates existing installs to Yazgı male-02 once;
      // later explicit voice choices remain persistent.
      setVoiceProfile(saved.voiceProfile);
      setSpeechRate(saved.speechRate ?? 1.0);
      UltronVoice.setVoiceProfile(saved.voiceProfile).catch(() => {});
    }).catch(() => {}).finally(() => setSettingsReady(true));
    let active = true;
    getInstalledModelPath().then(async path => {
      if (!active) return;
      setModelInstalled(!!path);
      if (path) {
        setModelStatus('Model belleğe yükleniyor…');
        try {
          await loadLocalModel(path);
          if (active) {
            setLocalModelReady(true);
            setModelStatus('ULTRON yerel zekâsı aktif.');
          }
        } catch (error) {
          if (active) setModelStatus(error instanceof Error ? error.message : 'Model otomatik yüklenemedi. Ayarlardan tekrar deneyebilirsin.');
        }
      }
    }).catch(() => {});
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (settingsReady) writeSettings({ voiceEnabled: voice, visualMode: visual, introEnabled, voiceProfile, speechRate }).catch(() => {});
  }, [voice, visual, introEnabled, voiceProfile, speechRate, settingsReady]);

  useEffect(() => {
    if (settingsReady) UltronVoice.setSpeechRate(speechRate).catch(() => {});
  }, [speechRate, settingsReady]);

  useEffect(() => {
    UltronVoice.setVoiceProfile(voiceProfile).catch(() => {});
    setVoiceLabel(voiceProfile === 'SUPERTONIC_MALE_02' ? 'Supertonic 3 · Male #02 Deep · Serious · yerel ONNX' : 'Android Türkçe TTS · yedek');
  }, [voiceProfile]);

  useEffect(() => {
    NavigationBar.setBehaviorAsync('overlay-swipe').catch(() => {});
    NavigationBar.setVisibilityAsync('hidden').catch(() => {});
    return () => { NavigationBar.setVisibilityAsync('visible').catch(() => {}); };
  }, []);

  useEffect(() => {
    if (!settingsReady || !introEnabled) return;
    setIntroVisible(true);
    introProgress.setValue(0);
    Animated.sequence([
      Animated.delay(120),
      Animated.timing(introProgress, { toValue: 1, duration: 1880, useNativeDriver: true })
    ]).start(({ finished }) => { if (finished) setIntroVisible(false); });
  }, [settingsReady, introEnabled, introProgress]);

  useEffect(() => {
    initDb().then(async () => {
      const [history, db] = await Promise.all([loadMessages(), dbPromise]);
      setMessages(history);
      setNotes(await db.getAllAsync<{id:number;text:string}>('SELECT id, text FROM notes ORDER BY id DESC'));
    }).catch(() => Alert.alert('Veritabanı', 'Yerel hafıza başlatılamadı.'));
  }, []);

  const speak = (text: string) => {
    if (!voice) return;
    const pauseWakeListener = wakeListening;
    if (pauseWakeListener) UltronVoice.setWakeWordPaused(true).catch(() => {});
    setSpeaking(true);
    void UltronVoice.speak(text).catch(() => {}).finally(() => {
      setSpeaking(false);
      if (pauseWakeListener) UltronVoice.setWakeWordPaused(false).catch(() => {});
    });
  };

  const toggleVoice = () => {
    if (voice) {
      UltronVoice.stopSpeaking().catch(() => {});
      setSpeaking(false);
    }
    setVoice(!voice);
  };

  useEffect(() => {
    if (!speaking) { voicePulse.setValue(1); return; }
    const loop = Animated.loop(Animated.sequence([
      Animated.timing(voicePulse,{toValue:1.065,duration:260,useNativeDriver:true}),
      Animated.timing(voicePulse,{toValue:1,duration:260,useNativeDriver:true})
    ]));
    loop.start();
    return () => loop.stop();
  },[speaking,voicePulse]);
  const toggleDictation = async () => {
    if (dictating) { await UltronVoice.stopDictation().catch(() => {}); setVoiceStatus('Konuşma tamamlanıyor…'); return; }
    if (Platform.OS !== 'android') { Alert.alert('Sesle yazma', 'Bu sürümde sesle yazma Android üzerinde destekleniyor.'); return; }
    const permission = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
    if (permission !== PermissionsAndroid.RESULTS.GRANTED) { Alert.alert('Mikrofon izni gerekli', 'Sesini metne çevirebilmem için mikrofon izni vermelisin.'); return; }
    try { await UltronVoice.startDictation(); setDictating(true); }
    catch (error) { setDictating(false); Alert.alert('Ses tanıma başlatılamadı', error instanceof Error ? error.message : 'Cihazın konuşma tanıma servisi kullanılamıyor.'); }
  };

  const send = async (voiceText?: string): Promise<void> => {
    const text = (voiceText ?? prompt).trim();
    if (!text || busy) return;
    const endVoiceSession = /^(?:(?:hey|lan|naber)\\s+ultron[,.! ]*)?(?:arama(?:\\s+modunu)?\\s+(?:kapat|bitir)|aramayı\\s+(?:kapat|bitir)|aramayi\\s+(?:kapat|bitir)|sohbeti\\s+bitir|dinlemeyi\\s+(?:durdur|kapat)|görüşürüz|goruşuruz|iyi geceler|bay bay|tamam kapat)$/i.test(text.toLocaleLowerCase('tr-TR').trim());
    if (wakeListening && endVoiceSession) {
      setPrompt('');
      setBusy(true);
      const userMessage: Message = { id: Date.now(), role: 'user', text };
      setMessages(old => [...old, userMessage]);
      await saveMessage('user', text);
      let farewell = 'Pekâlâ. Şimdilik sessizliğe geçiyorum; çağırdığında yine buradayım.';
      if (localModelReady) {
        try {
          farewell = (await askLocalModel([
            { role: 'system', content: ULTRON_PERSONALITY.systemPrompt + '\\n\\nKullanıcı sesli sohbeti bitirmek istiyor. ULTRON kişiliğine tamamen uygun, kısa, doğal, bağlama göre değişen bir vedalaşma cümlesi üret. Robotik sabit kalıp kullanma, arama modunu kapattığını doğal biçimde belli et. Yalnızca söylenecek cümleyi yaz.' },
            ...messages.slice(-4).map(m => ({ role: m.role, content: m.text.slice(-320) })) as { role: 'user' | 'assistant'; content: string }[],
            { role: 'user', content: text }
          ])).trim() || farewell;
        } catch { /* Use the brief personality-style fallback if local generation fails. */ }
      }
      const assistantMessage: Message = { id: Date.now() + 1, role: 'assistant', text: farewell };
      setMessages(old => [...old, assistantMessage]);
      await saveMessage('assistant', farewell);
      await UltronVoice.stopWakeWord().catch(() => false);
      setWakeListening(false);
      setVoiceStatus('Arama modu kapatıldı.');
      setBusy(false);
      void UltronVoice.speak(farewell).catch(() => {});
      return;
    }
    if (typingMessageId !== null) {
      setTypedText(typingTargetRef.current);
      setTypingMessageId(null);
    }
    setPrompt(''); setBusy(true); setSources([]);
    const phoneCallHandled = await handlePhoneCallCommand(text);
    const communicationHandled = phoneCallHandled || await handleCommunicationCommand(text);
    if (!communicationHandled) {
      const appHandled = await handleAppLaunchCommand(text);
      if (appHandled) {
        const confirmation = 'İstediğin uygulamayı açma komutunu işledim.';
        const userMessage: Message = { id: Date.now(), role: 'user', text };
        const assistantMessage: Message = { id: Date.now() + 1, role: 'assistant', text: confirmation };
        setMessages(old => [...old, userMessage, assistantMessage]);
        await saveMessage('user', text);
        await saveMessage('assistant', confirmation);
        speak(confirmation);
        setBusy(false);
        return;
      }
    }
    if (communicationHandled) {
      const confirmation = phoneCallHandled
        ? 'Rehber eşleşmesini buldum. Arama başlamadan önce onay penceresini açtım.'
        : 'İşlem hazır. Uygulamayı açmadan ve mesajı göndermeden önce onayını istedim; son gönderim senin kontrolünde.';
      const userMessage: Message = { id: Date.now(), role: 'user', text };
      const assistantMessage: Message = { id: Date.now() + 1, role: 'assistant', text: confirmation };
      setMessages(old => [...old, userMessage, assistantMessage]);
      await saveMessage('user', text);
      await saveMessage('assistant', confirmation);
      speak(confirmation);
      setBusy(false);
      return;
    }
    const user: Message = { id: Date.now(), role: 'user', text };
    setMessages(old => [...old, user]);
    // Persist without blocking model inference; SQLite writes remain queued,
    // while the response can start immediately.
    void saveMessage('user', text);
    const botId = Date.now() + 1;
    // The chat view renders a live thinking indicator while the response is being prepared.
    let answer = '';
    let results: WebSource[] = [];
    try {
      let researchContext = '';
      const researchRequested = isResearchRequest(text);
      let researchAvailable = false;
      if (researchRequested) {
        try {
          results = await searchWeb(text);
          researchAvailable = true;
          setOnline(true);
          setSources(results);
          researchContext = results.slice(0, 3).map((item, i) => `[Kaynak ${i + 1}] ${item.title}\n${item.extract.slice(0, 420)}\nURL: ${item.url}`).join('\n\n');
          if (!results.length) researchContext = 'İnternet bağlantısı mevcut; ancak arama sağlayıcısı bu sorgu için kullanılabilir kaynak döndürmedi.';
        } catch {
          setOnline(false);
          setSources([]);
          researchContext = 'İnternet bağlantısına veya arama sağlayıcısına erişilemiyor. Çevrimdışı modda yalnızca yerel modelin önceden öğrendiği bilgilerle yanıt ver. Güncel bilgi veya doğrulanmamış kaynak uydurma; bağlantı olmadığını açıkça belirt.';
        }
      }
      if (localModelReady) {
        const history = messages.slice(-3).map(m => ({ role: m.role, content: m.text.slice(-480) })) as { role: 'user' | 'assistant'; content: string }[];
        const userContent = researchRequested
          ? researchAvailable
            ? `Soru: ${text}\n\nAraştırma bulguları:\n${researchContext}\n\nBulguları kullanarak doğrudan soruyu cevapla. İlk cümlede sonucu söyle. Doğal ve kısa Türkçe konuş; kaynakları ham listeleme. İlgili iddialara [1], [2] ekle. Kaynaklar soruyu cevaplamıyorsa bunu açıkça belirt, bilgi uydurma.`
            : `Kullanıcının araştırma isteği: ${text}\n\nDurum: ${researchContext}\n\nGörevin: Çevrimdışı bilgi sınırlarını dürüstçe belirt. Bildiğin genel bilgileri paylaşabilirsin; güncel veriyi, kaynakları veya doğrulayamadığın ayrıntıları uydurma.`
          : text;
        answer = await askLocalModel([
          { role: 'system', content: ULTRON_PERSONALITY.systemPrompt },
          ...history,
          { role: 'user', content: userContent },
        ]);
        if (!answer.trim()) answer = 'Yanıt oluşturamadım. Sorunu biraz farklı ifade ederek tekrar deneyebilir misin?';
      } else if (researchRequested) {
        answer = researchAvailable && results.length
          ? 'Araştırmayı tamamladım ve bulduğum kaynakları konuşmaya ekledim. Ancak bunları doğal bir yanıt hâlinde sentezleyebilmem için yerel yapay zekâ modelini indirip belleğe yüklemen gerekiyor. Şimdilik bulguların kısa özeti:\n\n' + results.slice(0,3).map((item,i)=>'• '+item.title+': '+item.extract).join('\n\n')
          : researchAvailable
            ? 'Bağlantı var; ancak bu sorgu için kullanılabilir kaynak bulamadım.'
            : 'İnternet bağlantısı bulunamadı. Çevrimdışı araştırma yanıtlarını oluşturabilmem için yerel yapay zekâ modelinin cihazda yüklü ve hazır olması gerekiyor.';
      } else {
        answer = quickGreeting(text) ?? 'ULTRON modeli henüz hazır değil. Ayarlar bölümünden yerel modeli indirip yüklediğinde seninle doğal şekilde sohbet edebileceğim.';
      }
    } catch (error) {
      answer = error instanceof Error ? `İşlem tamamlanamadı: ${error.message}` : 'ULTRON şu anda yanıt oluşturamadı.';
    }
    typingTargetRef.current = answer;
    setTypedText('');
    setTypingMessageId(botId);
    setMessages(old => [...old, { id: botId, role: 'assistant', text: answer }]);
    await saveMessage('assistant', answer);
    speak(answer);
    setBusy(false);
  };

  sendVoiceTextRef.current = send;

  const installModel = async () => {
    if (modelBusy) return;
    setModelBusy(true); setModelProgress(0); setModelStatus('Model indiriliyor…');
    try {
      await downloadModel(setModelProgress);
      setModelInstalled(true); setModelStatus('Gemma indirildi. Şimdi cihazda yükleyebilirsin.');
      Alert.alert('İndirme tamamlandı', 'Gemma 4 E2B modeli cihaza kaydedildi. Şimdi “Modeli belleğe yükle” seçeneğine dokun.');
    } catch (error) {
      setModelStatus(error instanceof Error ? error.message : 'Model indirilemedi.');
      Alert.alert('Model indirilemedi', error instanceof Error ? error.message : 'Bağlantını kontrol edip yeniden dene.');
    } finally { setModelBusy(false); }
  };
  const installSupertonicPack = async () => {
    if (supertonicBusy) return;
    setSupertonicBusy(true);
    setSupertonicStatus('Supertonic 3 INT8 model paketi indiriliyor…');
    try {
      const result = await UltronVoice.installSupertonicModelPack();
      const installed = await UltronVoice.isSupertonicModelPackInstalled();
      setSupertonicInstalled(installed);
      setSupertonicStatus(installed ? result : 'Model paketi kuruldu ancak doğrulama tamamlanamadı.');
      if (installed) Alert.alert('Supertonic hazır', 'Male #02 Deep · Serious artık cihaz üzerinde, çevrimdışı kullanılabilir.');
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Supertonic ses paketi kurulamadı.';
      setSupertonicStatus(message);
      Alert.alert('Supertonic kurulamadı', message);
    } finally { setSupertonicBusy(false); }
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
  const removeModel = () => Alert.alert('Modeli sil', 'Yaklaşık 2,59 GB Gemma 4 E2B model dosyası cihazdan silinecek.', [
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

  const installVosk = async () => {
    if (voskBusy) return;
    setVoskBusy(true); setVoiceStatus('Türkçe ses modeli indiriliyor…');
    try {
      const result = await UltronVoice.installModel();
      setVoskInstalled(true); setVoiceStatus(result);
      Alert.alert('Vosk hazır', 'Türkçe çevrimdışı ses modeli cihaza kuruldu.');
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Ses modeli indirilemedi.';
      setVoiceStatus(message); Alert.alert('Vosk kurulamadı', message);
    } finally { setVoskBusy(false); }
  };
  const toggleWakeWord = async () => {
    if (wakeListening) {
      await UltronVoice.stopWakeWord(); setWakeListening(false); setVoiceStatus('Uyandırma kapatıldı.'); return;
    }
    if (!voskInstalled) return Alert.alert('Önce modeli kur', 'Türkçe Vosk ses modelini önce indir.');
    const permission = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
    if (permission !== PermissionsAndroid.RESULTS.GRANTED) return Alert.alert('Mikrofon izni gerekli', 'Uyandırma kelimesi için mikrofon izni vermen gerekiyor.');
    const notificationPermission = await Notifications.getPermissionsAsync();
    if (!notificationPermission.granted) {
      const requested = await Notifications.requestPermissionsAsync();
      if (!requested.granted) return Alert.alert('Bildirim izni gerekli', 'Mikrofon servisi çalışırken Android bildirimi görünür olmalı.');
    }
    try {
      await UltronVoice.startWakeWord(); setWakeListening(true); setVoiceStatus('Dinleme açık. “Ultron” diyebilirsin.');
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Uyandırma servisi başlatılamadı.';
      setVoiceStatus(message); Alert.alert('Ses servisi başlatılamadı', message);
    }
  };

  return <SafeAreaView style={s.root} edges={['top','left','right','bottom']}>
    <StatusBar style="light" hidden backgroundColor="#000000" />
    <View style={s.top}>
      <View style={{flex:1}}><Text style={s.kicker}>PERSONAL INTELLIGENCE SYSTEM</Text><Text style={s.logo}>ULTRON<Text style={{color:red}}>.</Text></Text></View>
      <View style={s.status}><View style={[s.dot,{backgroundColor:online?'#55d68b':red}]}/><Text style={s.statusText}>AUTO RESEARCH</Text></View>
    </View>
    <KeyboardAvoidingView style={{flex:1}} behavior="padding" keyboardVerticalOffset={Platform.OS==='android'?0:8}>
      <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={[s.body,{paddingBottom:24+insets.bottom}]}>
        {tab === 'CORE' && <>
          <View style={s.hudHeader}>
            <View><Text style={s.hudBrand}>ULTRON</Text><Text style={s.hudStatus}>● SİSTEM AKTİF</Text></View>
            <View style={s.hudClock}><Text style={s.hudTime}>{new Date().toLocaleTimeString('tr-TR',{hour:'2-digit',minute:'2-digit'})}</Text><Text style={s.hudDate}>{new Date().toLocaleDateString('tr-TR',{day:'2-digit',month:'short'})}</Text></View>
          </View>
          <View style={s.hudStage}>
            <Animated.View style={[s.hudRing,{transform:[{scale:voicePulse}]}]}/><Animated.View style={[s.hudRingInner,{transform:[{scale:voicePulse}]}]}/> 
            {visual === 'FACE'
              ? <UltronFace pulse={voicePulse} speaking={speaking}/>
              : <Animated.View style={[s.coreReactor,{transform:[{scale:voicePulse}]}]}><Text style={s.coreGlyph}>✦</Text></Animated.View>}
          </View>
          <View style={s.hudGrid}>
            <HudPanel title="YEREL ZEKA" value={localModelReady?'AKTİF':'HAZIR DEĞİL'} detail={localModelReady?'Cihaz üzerinde çalışıyor':'Ayarlar bölümünden model yükle'} />
            <HudPanel title="VOSK SES" value={voskInstalled?'KURULU':'KURULMADI'} detail={wakeListening?'Uyandırma dinlemesi açık':'Çevrimdışı Türkçe tanıma'} />
            <HudPanel title="ARAŞTIRMA" value="OTOMATİK" detail={online?'Son kontrol: bağlantı var':'Komut gelince bağlantı kontrolü'} />
            <HudPanel title="HAFIZA" value={String(messages.length)+' MESAJ'} detail={String(notes.length)+' kayıtlı not'} />
          </View>
          <Pressable style={s.voiceDock} onPress={()=>setTab('CHAT')}>
            <View style={s.micDisc}><Text style={s.micGlyph}>◖</Text></View>
            <View style={{flex:1}}><Text style={s.voiceTitle}>{wakeListening?'ULTRON DİNLİYOR':'SOHBETE HAZIR'}</Text><Text style={s.voiceSub}>{wakeListening?'Uyandırma kelimesini söyle':'Komut vermek için sohbete dokun'}</Text></View>
            <Text style={s.voiceArrow}>›</Text>
          </Pressable>
         </>}
        {tab === 'CHAT' && <>
          <View style={s.chatTopLine}>
            <View><Text style={s.chatTitle}>ULTRON</Text><Text style={s.chatSubtitle}>{localModelReady?'YEREL ZEKA AKTİF':'SOHBET MODU'} · ARAŞTIRMA OTOMATİK</Text></View>
          </View>
          <View style={s.chatHistoryPanel}>
            <ScrollView ref={chatScrollRef} style={s.chatHistory} contentContainerStyle={s.chatHistoryContent} keyboardShouldPersistTaps="handled" onContentSizeChange={() => chatScrollRef.current?.scrollToEnd({ animated: true })}>
              {messages.length===0 ? <View style={s.chatWelcome}><Text style={s.chatWelcomeMark}>U</Text><Text style={s.chatWelcomeTitle}>SİSTEM ÇEVRİMİÇİ</Text><Text style={s.chatWelcomeText}>Nasıl yardımcı olabilirim?</Text></View> : messages.map(m=><View key={m.id} style={[s.bubble,m.role==='user'?s.userBubble:s.botBubble]}><Text style={s.role}>{m.role==='user'?'SEN':'ULTRON'}</Text><Text style={s.message}>{m.id===typingMessageId ? typedText : m.text}{m.id===typingMessageId ? <Text style={{color:red}}>▍</Text> : null}</Text>{m.role==='assistant' && sources.length>0 && m.id===messages.filter(x=>x.role==='assistant').slice(-1)[0]?.id && <View style={s.inlineSources}><Text style={s.inlineSourceHeading}>KAYNAK NOTLARI</Text>{sources.map((source,i)=><Pressable key={source.url+i} onPress={()=>openExternal(source.url,'Kaynak')}><Text style={s.inlineSourceText}>[{i+1}] {source.title} ↗</Text></Pressable>)}</View>}</View>)}
              {busy && <View style={[s.bubble,s.botBubble]}><Text style={s.role}>ULTRON</Text><Text style={s.thinking}>Yanıt hazırlanıyor…</Text></View>}
            </ScrollView>
          </View>

        </>}
        {tab === 'APPS' && <>
          <Text style={s.section}>UYGULAMALAR & İZİNLER</Text>
          <Text style={s.sub}>ULTRON yalnızca Android'in izin verdiği bağlantıları açar. Uygulama açma, özel içeriğe erişim izni anlamına gelmez.</Text>
          <Text style={s.groupTitle}>UYGULAMA KISAYOLLARI</Text>
          <Action title="YOUTUBE" sub="Varsayılan uygulama veya tarayıcı" onPress={openYouTube}/>
          <Action title="INSTAGRAM" sub="Varsayılan uygulama veya tarayıcı" onPress={openInstagram}/>
          <Action title="TELEFON" sub="Arama ekranını kullanıcı onayıyla aç" onPress={dial}/>
          <Action title="MESAJLAR" sub="SMS uygulamasını aç; gönderim sende" onPress={sms}/>
          <Text style={s.groupTitle}>TÜM YÜKLÜ UYGULAMALAR</Text>
          <View style={s.modeNote}><Text style={s.actionTitle}>GENEL UYGULAMA BAŞLATICI</Text><Text style={s.noteText}>ULTRON artık Android'de açılabilir durumdaki yüklü uygulamaları isimlerinden bulabilir. Örneğin: “YouTube'u aç”, “Spotify'ı aç”, “Haritalar uygulamasını aç”. Uygulama içindeki her işlemi her uygulamada otomatik yapabildiği anlamına gelmez.</Text></View>
          <Text style={s.groupTitle}>SİSTEM İZİNLERİ</Text>
          <Action title="TAKVİM İZNİ" sub="Etkinlik eklemek için izin iste" onPress={addCalendar}/>
          <Action title="BİLDİRİM İZNİ" sub={permissions.notifications} onPress={requestNotifications}/>
          <Action title="BİLDİRİM TESTİ" sub="Beş saniye sonra örnek bildirim" onPress={testNotification}/>
          <View style={s.modeNote}><Text style={s.noteText}>Mikrofonla sesli komut ve çevrimdışı ULTRON uyandırma özelliği Ayarlar bölümünden, gerekli mikrofon ve bildirim izinleri verildikten sonra kullanılabilir. Ekran paylaşımı bu sürümde bulunmuyor.</Text></View>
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
          {settingsPage === 'HOME' && <>
            <Text style={s.section}>SİSTEM AYARLARI</Text>
            <Text style={s.sub}>Ayarları konu başlıklarına göre yönet.</Text>
            <SettingsCategory title="Bildirimler" detail="WhatsApp, Instagram, arama bildirimleri ve arka plan" icon="◉" onPress={() => setSettingsPage('NOTIFICATIONS')} />
            <SettingsCategory title="Ses ve konuşma" detail="Uyandırma, Supertonic sesi ve konuşma hızı" icon="♫" onPress={() => setSettingsPage('VOICE')} />
            <SettingsCategory title="Cihaz izinleri" detail="Bildirim erişimi, erişilebilirlik ve pil ayarları" icon="▣" onPress={() => setSettingsPage('PERMISSIONS')} />
            <SettingsCategory title="Yapay zekâ modeli" detail="Gemma yerel modeli ve cihazdaki çalışma durumu" icon="✧" onPress={() => setSettingsPage('AI')} />
            <SettingsCategory title="Görünüm" detail="Ana ekran yüzü ve açılış animasyonu" icon="◈" onPress={() => setSettingsPage('APPEARANCE')} />
          </>}
          {settingsPage !== 'HOME' && <>
            <Pressable style={s.settingsBack} onPress={() => setSettingsPage('HOME')}><Text style={s.settingsBackText}>‹  TÜM AYARLAR</Text></Pressable>
            <Text style={s.section}>{({NOTIFICATIONS:'BİLDİRİMLER',VOICE:'SES VE KONUŞMA',PERMISSIONS:'CİHAZ İZİNLERİ',AI:'YAPAY ZEKÂ MODELİ',APPEARANCE:'GÖRÜNÜM'} as Record<string,string>)[settingsPage] || 'SİSTEM AYARLARI'}</Text>
          </>}
          {settingsPage === 'VOICE' && <>
          <Text style={s.groupTitle}>ÇEVRİMDIŞI TÜRKÇE SES TANIMA · VOSK</Text>
          <View style={s.modeNote}><Text style={s.actionTitle}>ULTRON UYANDIRMA MOTORU</Text><Text style={s.noteText2}>{voiceStatus}</Text><Text style={s.noteText}>Türkçe ses modeli yaklaşık 35 MB. İlk kurulumda indirilir; sonrasında tanıma cihazda ve internetsiz çalışır. Dinleme yalnızca sen açtığında başlar ve sürekli bildirim gösterir.</Text></View>
          {!voskInstalled && <Pressable style={s.primary} onPress={installVosk} disabled={voskBusy}><Text style={s.primaryText}>{voskBusy?'MODEL İNDİRİLİYOR…':'TÜRKÇE VOSK MODELİNİ İNDİR · ~48 MB'}</Text></Pressable>}
          {voskInstalled && <Pressable style={wakeListening?s.dangerButton:s.primary} onPress={toggleWakeWord}><Text style={wakeListening?s.outlineText:s.primaryText}>{wakeListening?'ULTRON UYANDIRMAYI KAPAT':'“ULTRON” UYANDIRMA KELİMESİNİ AÇ'}</Text></Pressable>}
          <Text style={s.groupTitle}>ULTRON SES MOTORU</Text>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>SUPERTONIC 3 · MALE #02 DEEP / SERIOUS</Text>
            <Text style={s.noteText2}>{supertonicStatus}</Text>
            <Text style={s.noteText2}>Ana ses motoru Türkçe Supertonic M2'dir. Model ilk kurulumda indirilir, sonrasında tamamen cihaz üzerinde çalışır. Üretim hatasında Android Türkçe TTS yedeği devreye girer. Yazgı male-02 pasif durumdadır ve çağrılmaz.</Text>
          </View>
          {!supertonicInstalled && <Pressable style={s.primary} onPress={installSupertonicPack} disabled={supertonicBusy}><Text style={s.primaryText}>{supertonicBusy ? 'SUPERTONIC İNDİRİLİYOR…' : 'SUPERTONIC MODELİNİ YENİDEN İNDİR'}</Text></Pressable>}
          <View style={s.modeNote}>
            <View style={{flexDirection:'row',justifyContent:'space-between',alignItems:'center'}}>
              <Text style={s.actionTitle}>KONUŞMA HIZI</Text>
              <Text style={{color:red,fontSize:13,fontWeight:'900'}}>{speechRate.toFixed(2)}×</Text>
            </View>
            <Slider
              style={{width:'100%',height:42}}
              minimumValue={0.7}
              maximumValue={1.3}
              step={0.05}
              value={speechRate}
              onValueChange={setSpeechRate}
              minimumTrackTintColor={red}
              maximumTrackTintColor="#4a2529"
              thumbTintColor="#ff3945"
            />
            <View style={{flexDirection:'row',justifyContent:'space-between'}}>
              <Text style={s.noteText2}>YAVAŞ</Text>
              <Text style={s.noteText2}>NORMAL</Text>
              <Text style={s.noteText2}>HIZLI</Text>
            </View>
            <Text style={s.noteText2}>Bu ayar Supertonic ve Android TTS seslendirmesine uygulanır ve otomatik kaydedilir.</Text>
          </View>
          <View style={s.settingChoices}>
            <Pressable style={[s.settingChoice,voiceProfile==='SUPERTONIC_MALE_02'&&s.settingChoiceActive]} onPress={()=>setVoiceProfile('SUPERTONIC_MALE_02')}><Text style={[s.settingChoiceText,voiceProfile==='SUPERTONIC_MALE_02'&&s.settingChoiceTextActive]}>SUPERTONIC M2 · DEEP / SERIOUS</Text></Pressable>
            <Pressable style={[s.settingChoice,voiceProfile==='ANDROID_MALE'&&s.settingChoiceActive]} onPress={()=>setVoiceProfile('ANDROID_MALE')}><Text style={[s.settingChoiceText,voiceProfile==='ANDROID_MALE'&&s.settingChoiceTextActive]}>ANDROID TÜRKÇE TTS · YEDEK</Text></Pressable>
          </View>
          <Pressable style={s.primary} onPress={()=>speak('Merhaba. Ben ULTRON. Sistemler çevrimiçi. Komutunu bekliyorum.')}><Text style={s.primaryText}>SEÇİLİ SESİ TEST ET</Text></Pressable>
          <SettingsSwitch title="ULTRON seslendirme" value={voice} onValueChange={toggleVoice}/>
          <Pressable style={s.primary} onPress={()=>speak('Sistemler çevrimiçi. Komutunu bekliyorum.')}><Text style={s.primaryText}>ULTRON SESİNİ DİNLE</Text></Pressable>
          </>}
          {settingsPage === 'NOTIFICATIONS' && <>
          <Text style={s.groupTitle}>SEÇİCİ BİLDİRİM OKUMA</Text>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>ULTRON BİLDİRİM ASİSTANI</Text>
            <Text style={s.noteText2}>{notificationAccess ? 'Bildirim erişim izni: açık' : 'Bildirim erişim izni: kapalı'}</Text>
            <Text style={s.noteText2}>{notificationListenerConnected ? 'Dinleyici servisi: bağlı' : 'Dinleyici servisi: şu anda bağlı değil / durum bekleniyor'}</Text>
            <Text style={s.noteText2}>Son alınan bildirim: {lastNotificationText}</Text>
            <Text style={s.noteText}>ULTRON seçtiğin Instagram DM’lerini, WhatsApp sohbetlerini ve gelen aramaları Gemma 4 E2B ile cihaz üzerinde özetler; aynı model sohbet yanıtlarında da kullanılır. Bildirim gelir gelmez özetleme başlar ve sonuç arka planda da seslendirilir. Mesajlar kelimesi kelimesine okunmaz; bildirim içeriği kalıcı olarak kaydedilmez veya sunucuya gönderilmez. Hassas doğrulama ve güvenlik kodları seslendirilmez; ekran kilitliyken özetleme yapılmaz.</Text>
          </View>
          <Pressable style={s.primary} onPress={() => UltronVoice.openNotificationAccessSettings().catch(() => Alert.alert('Ayarlar açılamadı', 'Android bildirim erişimi ayarları açılamadı.'))}>
            <Text style={s.primaryText}>{notificationAccess ? 'BİLDİRİM ERİŞİMİNİ YÖNET' : 'BİLDİRİM ERİŞİMİNE İZİN VER'}</Text>
          </Pressable>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>GELEN ARAMA EKRANI ERİŞİMİ</Text>
            <Text style={s.noteText2}>Yalnızca desteklenen telefon arama ekranındaki arayan bilgisini ve yanıtla/reddet düğmelerini algılamak için kullanılır. Ekran görüntüsü kaydetmez ve diğer uygulamaların içeriğini taramaz.</Text>
          </View>
          <Pressable style={s.primary} onPress={() => UltronVoice.openCallAccessibilitySettings().catch(() => Alert.alert('Ayarlar açılamadı', 'Android erişilebilirlik ayarları açılamadı.'))}>
            <Text style={s.primaryText}>GELEN ARAMA EKRANI İZNİNİ AYARLA</Text>
          </Pressable>
          <Text style={s.groupTitle}>ARKA PLANDA ÇALIŞMA · SAMSUNG</Text>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>PİL KISITLAMASI</Text>
            <Text style={s.noteText2}>{batteryUnrestricted ? 'ULTRON için pil optimizasyonu kısıtlaması kaldırılmış görünüyor.' : 'Pil optimizasyonu ULTRON’un arka plan servislerini durdurabilir.'}</Text>
            <Text style={s.noteText}>Aşağıdaki düğme ULTRON’un Android uygulama ayarlarını açar. Pil bölümünde “Kısıtlanmamış” veya “Sınırsız” seçeneğini kullan. Samsung’da ayrıca Ayarlar → Pil → Arka plan kullanım sınırları → Hiç uyumayan uygulamalar bölümüne ULTRON’u ekleyebilirsin. Menü adları One UI sürümüne göre değişebilir.</Text>
          </View>
          <Pressable style={s.primary} onPress={() => UltronVoice.openAppBatterySettings().catch(() => Alert.alert('Ayarlar açılamadı', 'ULTRON uygulama ayarları açılamadı.'))}>
            <Text style={s.primaryText}>ULTRON PİL AYARLARINI AÇ</Text>
          </Pressable>
          <Text style={s.groupTitle}>WHATSAPP’TA SESLİ OKUNACAK SOHBETLER</Text>
          <Text style={s.noteText2}>Sohbetler, WhatsApp’tan en az bir bildirim geldikten sonra burada görünür. Seçmediğin sohbetler özetlenmez.</Text>
          {whatsAppChatCandidates.length === 0
            ? <View style={s.modeNote}><Text style={s.noteText2}>Henüz WhatsApp sohbeti algılanmadı. Bir sohbetten bildirim geldiğinde burada listelenecek.</Text></View>
            : whatsAppChatCandidates.map(chat => {
              const selected = selectedWhatsAppChats.includes(chat);
              return <Pressable key={chat} style={s.noteCard} onPress={() => {
                const next = selected ? selectedWhatsAppChats.filter(item => item !== chat) : [...selectedWhatsAppChats, chat];
                setSelectedWhatsAppChats(next);
                UltronVoice.setSelectedWhatsAppChats(next).catch(() => {
                  setSelectedWhatsAppChats(selectedWhatsAppChats);
                  Alert.alert("Ayar kaydedilemedi", "WhatsApp sohbet seçimi kaydedilemedi.");
                });
              }}>
                <Text style={{color:selected?red:"#777d87",fontSize:18,width:24}}>{selected?"☑":"□"}</Text>
                <Text style={s.actionTitle}>{chat}</Text>
                <Text style={[s.noteText2,{marginLeft:"auto"}]}>{selected?"OKUNACAK":"KAPALI"}</Text>
              </Pressable>;
            })}
          <Text style={s.groupTitle}>INSTAGRAM’DA SESLİ OKUNACAK DM’LER</Text>
          <Text style={s.noteText2}>Instagram DM gönderenleri, bildirimleri geldikçe burada listelenir. Yalnızca seçtiğin kişilerden gelen mesajlar özetlenir.</Text>
          {instagramDmCandidates.length === 0
            ? <View style={s.modeNote}><Text style={s.noteText2}>Henüz Instagram DM bildirimi algılanmadı. Bir DM bildirimi geldiğinde gönderen burada listelenecek.</Text></View>
            : instagramDmCandidates.map(chat => {
              const selected = selectedInstagramDms.includes(chat);
              return <Pressable key={chat} style={s.noteCard} onPress={() => {
                const next = selected ? selectedInstagramDms.filter(item => item !== chat) : [...selectedInstagramDms, chat];
                setSelectedInstagramDms(next);
                UltronVoice.setSelectedInstagramDms(next).catch(() => {
                  setSelectedInstagramDms(selectedInstagramDms);
                  Alert.alert('Ayar kaydedilemedi', 'Instagram DM seçimi kaydedilemedi.');
                });
              }}>
                <Text style={{color:selected?red:"#777d87",fontSize:18,width:24}}>{selected?"☑":"□"}</Text>
                <Text style={s.actionTitle}>{chat}</Text>
                <Text style={[s.noteText2,{marginLeft:"auto"}]}>{selected?"OKUNACAK":"KAPALI"}</Text>
              </Pressable>;
            })}
          <SettingsSwitch title="Bildirim özetlerini seslendir" value={readNotificationsAloud} onValueChange={next => {
            setReadNotificationsAloud(next);
            UltronVoice.setNotificationReadAloud(next).catch(() => {
              setReadNotificationsAloud(!next);
              Alert.alert('Ayar kaydedilemedi', 'Bildirim seslendirme ayarı değiştirilemedi.');
            });
          }}/>
          </>}
          {settingsPage === 'PERMISSIONS' && <>
            <Text style={s.groupTitle}>GELEN ARAMA EKRANI ERİŞİMİ</Text>
            <View style={s.modeNote}>
              <Text style={s.actionTitle}>ULTRON GELEN ARAMA EKRANI ASİSTANI</Text>
              <Text style={s.noteText2}>Gelen arama ekranındaki arayan bilgisini ve yanıtla/reddet kontrollerini kullanmak için Android erişilebilirlik izni gerekir.</Text>
            </View>
            <Pressable style={s.primary} onPress={() => UltronVoice.openCallAccessibilitySettings().catch(() => Alert.alert('Ayarlar açılamadı', 'Android erişilebilirlik ayarları açılamadı.'))}>
              <Text style={s.primaryText}>GELEN ARAMA EKRANI İZNİNİ AYARLA</Text>
            </Pressable>
            <Text style={s.groupTitle}>BİLDİRİM ERİŞİMİ</Text>
            <Text style={s.noteText2}>{notificationAccess ? 'Bildirim erişim izni açık.' : 'Bildirim erişim izni kapalı.'}</Text>
            <Pressable style={s.primary} onPress={() => UltronVoice.openNotificationAccessSettings().catch(() => Alert.alert('Ayarlar açılamadı', 'Android bildirim erişimi ayarları açılamadı.'))}>
              <Text style={s.primaryText}>{notificationAccess ? 'BİLDİRİM ERİŞİMİNİ YÖNET' : 'BİLDİRİM ERİŞİMİNE İZİN VER'}</Text>
            </Pressable>
            <Text style={s.groupTitle}>ARKA PLANDA ÇALIŞMA · SAMSUNG</Text>
            <View style={s.modeNote}>
              <Text style={s.actionTitle}>PİL KISITLAMASI</Text>
              <Text style={s.noteText2}>{batteryUnrestricted ? 'Pil optimizasyonu kısıtlaması kaldırılmış görünüyor.' : 'Pil optimizasyonu arka plan servislerini durdurabilir.'}</Text>
              <Text style={s.noteText}>Samsung’da Ayarlar → Pil → Arka plan kullanım sınırları → Hiç uyumayan uygulamalar bölümünden ULTRON’u ekleyebilirsin.</Text>
            </View>
            <Pressable style={s.primary} onPress={() => UltronVoice.openAppBatterySettings().catch(() => Alert.alert('Ayarlar açılamadı', 'ULTRON uygulama ayarları açılamadı.'))}>
              <Text style={s.primaryText}>ULTRON PİL AYARLARINI AÇ</Text>
            </Pressable>
          </>}
          {settingsPage === 'APPEARANCE' && <>
          <Text style={s.groupTitle}>ANA EKRAN GÖRÜNÜMÜ</Text>
          <View style={s.settingChoices}>{([['FACE','Robotik yüz'],['CORE','Enerji çekirdeği']] as const).map(([mode,label])=><Pressable key={mode} onPress={()=>setVisual(mode)} style={[s.settingChoice,visual===mode&&s.settingChoiceActive]}><Text style={[s.settingChoiceText,visual===mode&&s.settingChoiceTextActive]}>{label}</Text></Pressable>)}</View>
          <SettingsSwitch title="Açılış animasyonu" value={introEnabled} onValueChange={setIntroEnabled}/>
          </>}
          {settingsPage === 'AI' && <>
          <Text style={s.groupTitle}>YEREL YAPAY ZEKÂ · CİHAZ ÜZERİNDE</Text>
          <View style={s.modeNote}>
            <Text style={s.actionTitle}>{MODEL.name}</Text>
            <Text style={s.actionSub}>Parametre: {MODEL.parameters} · İndirme: {MODEL.sizeLabel} · Çalışma belleği cihazın GPU/CPU desteğine göre değişir · Çalışma: çevrimdışı</Text>
            <Text style={s.noteText2}>{modelStatus}</Text>
            {modelBusy && <Text style={s.noteText2}>{modelProgress > 0 ? `İndirme: ${Math.round(modelProgress*100)}%` : 'Hazırlanıyor…'}</Text>}
          </View>
          {!modelInstalled && <Pressable style={s.primary} onPress={installModel} disabled={modelBusy}><Text style={s.primaryText}>{modelBusy?'İNDİRİLİYOR…':"GEMMA 4 E2B'Yİ İNDİR · 2,59 GB"}</Text></Pressable>}
          {modelInstalled && !localModelReady && <Pressable style={s.primary} onPress={activateModel} disabled={modelBusy}><Text style={s.primaryText}>{modelBusy?'YÜKLENİYOR…':'MODELİ BELLEĞE YÜKLE'}</Text></Pressable>}
          {localModelReady && <View style={s.modeNote}><Text style={s.role}>YEREL MOTOR AKTİF</Text><Text style={s.message}>Yanıtlar telefonunda üretiliyor. Araştırma gerektirmeyen sohbetler çevrimdışı kalır; araştırma komutlarında bağlantı otomatik kontrol edilir.</Text><Pressable onPress={async()=>{await unloadLocalModel();setLocalModelReady(false);setModelStatus('Model bellekten çıkarıldı.');}}><Text style={s.delete}>MODELİ BELLEKTEN ÇIKAR</Text></Pressable></View>}
          {modelInstalled && <Pressable style={s.dangerButton} onPress={removeModel}><Text style={s.outlineText}>MODEL DOSYASINI SİL</Text></Pressable>}
          <Text style={s.noteText}>{ULTRON_PERSONALITY.description}{'\n\n'}Araştırma modu daima hazırdır; yalnızca araştırma isteği algılandığında bağlantı denenir. Görünüm ve ses tercihleri otomatik kaydedilir. Model indirildikten sonra uçak modunda da çalışabilir. Vosk tabanlı Türkçe çevrimdışı uyandırma ve komut tanıma ayarlardan açılabilir. Uygulama ekranı arka planda gizlice izlemez.</Text>
          </>}
        </>}
     </ScrollView>
      {tab === 'CHAT' && <View style={s.chatControls}>
        <View style={s.composerRow}>
          <TextInput value={prompt} onChangeText={setPrompt} placeholder={dictating ? 'Dinliyorum…' : "ULTRON'a mesaj yaz..."} placeholderTextColor={muted} style={s.composerInput} multiline/>
          <Pressable accessibilityLabel={dictating ? 'Ses tanımayı durdur' : 'Konuşmayı metne çevir'} style={[s.micButton,dictating&&s.micButtonActive]} onPress={() => { void toggleDictation(); }}><Text style={s.micButtonText}>{dictating?'■':'🎙'}</Text></Pressable>
          <Pressable style={[s.sendButton,busy&&{opacity:0.55}]} onPress={() => { void send(); }} disabled={busy}><Text style={s.sendButtonText}>{busy?'…':'➤'}</Text></Pressable>
        </View>
        <View style={s.chatFooter}><Text style={s.chatFooterText}>{dictating?'Dinliyorum; metni göndermeden önce düzenleyebilirsin.':'Araştırma komutlarında bağlantı otomatik kontrol edilir'}</Text><Pressable onPress={toggleVoice}><Text style={s.chatFooterAction}>SESLENDİRME {voice?'AÇIK':'KAPALI'}</Text></Pressable></View>
      </View>}
    </KeyboardAvoidingView>
    {!keyboardVisible && <View style={[s.nav,{paddingBottom:Math.max(insets.bottom,8)}]}>
      {([['CORE','⌂','ÇEKİRDEK'],['CHAT','◉','SOHBET'],['APPS','⛓','BAĞLANTILAR'],['MEMORY','◈','HAFIZA'],['SETTINGS','⚙','AYAR']] as [Tab,string,string][]).map(([id,glyph,label])=><Pressable key={id} onPress={()=>{setTab(id);if(id==='SETTINGS')setSettingsPage('HOME');}} style={s.navItem}><Text style={[s.navIcon,tab===id&&{color:red}]}>{glyph}</Text><Text style={[s.navText,tab===id&&{color:red}]}>{label}</Text><View style={[s.navLine,tab===id&&{backgroundColor:red}]}/></Pressable>)}
    </View>}
    {introVisible && <Animated.View pointerEvents="none" style={[s.introOverlay,{opacity:introProgress.interpolate({inputRange:[0,0.82,1],outputRange:[1,1,0]})}]}>
      <Text style={s.introKicker}>INITIALIZING SYSTEM</Text>
      <View style={s.introAssembly}>
        <Animated.View style={[s.introPlate,s.introPlateTop,{transform:[{translateY:introProgress.interpolate({inputRange:[0,1],outputRange:[-105,0]})}]}]}/>
        <Animated.View style={[s.introPlate,s.introPlateLeft,{transform:[{translateX:introProgress.interpolate({inputRange:[0,1],outputRange:[-120,0]})}]}]}/>
        <Animated.View style={[s.introPlate,s.introPlateRight,{transform:[{translateX:introProgress.interpolate({inputRange:[0,1],outputRange:[120,0]})}]}]}/>
        <Animated.View style={[s.introCore,{opacity:introProgress.interpolate({inputRange:[0.25,0.65,1],outputRange:[0,1,1]}),transform:[{scale:introProgress.interpolate({inputRange:[0,0.7,1],outputRange:[0.2,1.15,1]})}]}]}><Text style={s.introCoreText}>U</Text></Animated.View>
        <Animated.View style={[s.introPlate,s.introPlateBottom,{transform:[{translateY:introProgress.interpolate({inputRange:[0,1],outputRange:[105,0]})}]}]}/>
      </View>
      <Text style={s.introLogo}>ULTRON</Text><Text style={s.introReady}>SYSTEM ONLINE</Text>
    </Animated.View>}
  </SafeAreaView>;
}
export default function App() { return <SafeAreaProvider><AppShell/></SafeAreaProvider>; }
function SettingsCategory({title,detail,icon,onPress}:{title:string;detail:string;icon:string;onPress:()=>void}) {
  return <Pressable onPress={onPress} style={s.settingsCategory}>
    <View style={s.settingsCategoryIcon}><Text style={s.settingsCategoryGlyph}>{icon}</Text></View>
    <View style={{flex:1}}><Text style={s.settingsCategoryTitle}>{title}</Text><Text style={s.settingsCategoryDetail}>{detail}</Text></View>
    <Text style={s.settingsChevron}>›</Text>
  </Pressable>;
}
function SettingsSwitch({title,value,onValueChange}:{title:string;value:boolean;onValueChange:(value:boolean)=>void}) {
  return <View style={s.settingsSwitchRow}>
    <Text style={s.settingsSwitchTitle}>{title}</Text>
    <Switch value={value} onValueChange={onValueChange} trackColor={{false:'#454545',true:'#8b1823'}} thumbColor={value?'#ff3945':'#d7d7d7'} />
  </View>;
}
function HudPanel({title,value,detail}:{title:string;value:string;detail:string}) { return <View style={s.hudPanel}><Text style={s.hudPanelTitle}>{title}</Text><Text style={s.hudPanelValue}>{value}</Text><Text style={s.hudPanelDetail}>{detail}</Text></View>; }
function UltronFace({pulse,speaking}:{pulse:Animated.Value;speaking:boolean}) { const faceUri = Image.resolveAssetSource(require('./assets/ultron-face.svg')).uri; return <View style={s.faceStage}><Animated.View style={{transform:[{scale:pulse}]}}><SvgUri uri={faceUri} width={292} height={292}/></Animated.View></View>; }
function Action({title,sub,onPress}:{title:string;sub:string;onPress:()=>void}) { return <Pressable onPress={onPress} style={s.action}><Text style={s.actionTitle}>{title}</Text><Text style={s.actionSub}>{sub}</Text></Pressable>; }
function Metric({label,value}:{label:string;value:string}) { return <View style={s.metric}><Text style={s.metricValue}>{value}</Text><Text style={s.metricLabel}>{label}</Text></View>; }
const s=StyleSheet.create({
 root:{flex:1,backgroundColor:'#000000'},
 hudHeader:{flexDirection:'row',justifyContent:'space-between',alignItems:'center',padding:14,borderWidth:1,borderColor:'#7a1118',backgroundColor:'#090303',borderRadius:8},hudBrand:{fontSize:25,fontWeight:'900',letterSpacing:5,color:'#e6e8ec',textShadowColor:red,textShadowRadius:12},hudStatus:{color:'#ff303b',fontSize:9,letterSpacing:1.6,marginTop:4},hudClock:{alignItems:'flex-end'},hudTime:{color:'#f3f3f5',fontSize:22,fontWeight:'300'},hudDate:{color:muted,fontSize:9,letterSpacing:1,marginTop:2},hudStage:{height:370,alignItems:'center',justifyContent:'center',overflow:'hidden',backgroundColor:'#050101',borderWidth:1,borderColor:'#3b080d',borderRadius:10},hudRing:{position:'absolute',width:290,height:290,borderRadius:150,backgroundColor:'#310006',borderWidth:1,borderColor:'#65000d',opacity:0.42},hudRingInner:{position:'absolute',width:220,height:220,borderRadius:120,backgroundColor:'#4a0008',borderWidth:1,borderColor:'#79000f',opacity:0.34},hudGrid:{flexDirection:'row',flexWrap:'wrap',gap:8},hudPanel:{width:'48%',flexGrow:1,minHeight:78,padding:11,backgroundColor:'#080404',borderWidth:1,borderColor:'#651018',borderRadius:6},hudPanelTitle:{color:'#ff3945',fontSize:8,letterSpacing:1.5},hudPanelValue:{color:'#f1f1f3',fontSize:16,fontWeight:'800',marginTop:7},hudPanelDetail:{color:muted,fontSize:9,marginTop:4},voiceDock:{flexDirection:'row',alignItems:'center',gap:12,padding:13,borderWidth:1,borderColor:'#a01822',backgroundColor:'#100305',borderRadius:8},micDisc:{width:46,height:46,borderRadius:24,borderWidth:1,borderColor:red,alignItems:'center',justifyContent:'center',backgroundColor:'#260307'},micGlyph:{fontSize:25,color:'#ff3540'},voiceTitle:{color:'#f4f4f5',fontSize:12,fontWeight:'800',letterSpacing:1},voiceSub:{color:muted,fontSize:9,marginTop:4},voiceArrow:{color:red,fontSize:28},coreReactor:{width:190,height:190,borderRadius:100,borderWidth:2,borderColor:red,backgroundColor:'#160204',alignItems:'center',justifyContent:'center',shadowColor:red,shadowOpacity:1,shadowRadius:26},coreGlyph:{color:'#ff3945',fontSize:76},faceStage:{width:300,height:300,alignItems:'center',justifyContent:'center'},facePlate:{width:154,height:190,backgroundColor:'#140306',borderWidth:2,borderColor:'#e31b2b',borderTopLeftRadius:62,borderTopRightRadius:62,borderBottomLeftRadius:44,borderBottomRightRadius:44,alignItems:'center',justifyContent:'center',shadowColor:red,shadowOpacity:1,shadowRadius:20},faceCrown:{position:'absolute',top:-12,width:90,height:32,backgroundColor:'#27070b',borderWidth:1,borderColor:'#f22b39',transform:[{rotate:'0deg'}]},faceEyeRow:{flexDirection:'row',gap:28,marginTop:12},faceEye:{width:30,height:7,backgroundColor:'#ff1c2c',transform:[{skewX:'-18deg'}],shadowColor:red,shadowOpacity:1,shadowRadius:10},faceNose:{width:22,height:34,borderLeftWidth:2,borderRightWidth:2,borderColor:'#a91c28',marginTop:12},faceMouth:{width:54,height:12,borderBottomWidth:3,borderColor:'#e31b2b',marginTop:8},faceJaw:{position:'absolute',bottom:16,width:92,height:25,borderBottomWidth:2,borderColor:'#e31b2b',borderRadius:22},chatTopLine:{flexDirection:'row',justifyContent:'space-between',alignItems:'center',paddingBottom:12,borderBottomWidth:1,borderColor:'#351016'},chatTitle:{color:'#f1f2f4',fontSize:23,fontWeight:'900',letterSpacing:4},chatSubtitle:{color:muted,fontSize:8,letterSpacing:1,marginTop:4},researchToggle:{borderWidth:1,borderColor:'#5d1219',borderRadius:18,paddingVertical:8,paddingHorizontal:12},researchToggleText:{color:'#ff3945',fontSize:9,fontWeight:'800'},chatHistoryPanel:{flex:1,minHeight:280,backgroundColor:'#050505',borderWidth:1,borderColor:'#291014',borderRadius:10,padding:10},chatWelcome:{flex:1,minHeight:260,alignItems:'center',justifyContent:'center'},chatWelcomeMark:{color:'#ff1b2b',fontSize:58,fontWeight:'900',textShadowColor:red,textShadowRadius:20},chatWelcomeTitle:{color:'#f0f1f3',fontSize:13,fontWeight:'800',letterSpacing:2,marginTop:12},chatWelcomeText:{color:muted,fontSize:12,marginTop:8},chatControls:{paddingTop:8,paddingBottom:6,paddingHorizontal:16,backgroundColor:'#000000',borderTopWidth:1,borderColor:'#291014'},chatFooter:{flexDirection:'row',justifyContent:'space-between',alignItems:'center',paddingHorizontal:4,paddingTop:7},chatFooterText:{color:'#777d87',fontSize:8},chatFooterAction:{color:'#ff3945',fontSize:8,fontWeight:'800',letterSpacing:1},inlineSources:{borderTopWidth:1,borderColor:'#4a1118',marginTop:10,paddingTop:8,gap:6},inlineSourceHeading:{color:'#ff3945',fontSize:8,letterSpacing:1.3},inlineSourceText:{color:'#e4a0a5',fontSize:10},thinking:{color:'#aeb4bd',fontSize:11,fontStyle:'italic'},
 settingsCategory:{flexDirection:'row',alignItems:'center',gap:13,padding:15,backgroundColor:'#111111',borderRadius:18,marginTop:10,borderWidth:1,borderColor:'#242424'},settingsCategoryIcon:{width:42,height:42,borderRadius:22,backgroundColor:'#27070b',alignItems:'center',justifyContent:'center'},settingsCategoryGlyph:{color:'#ff3945',fontSize:21,fontWeight:'800'},settingsCategoryTitle:{color:'#f0f1f3',fontSize:15,fontWeight:'700'},settingsCategoryDetail:{color:'#9299a5',fontSize:10,marginTop:4,lineHeight:15},settingsChevron:{color:'#ff3945',fontSize:28,marginLeft:4},settingsBack:{paddingVertical:9,paddingHorizontal:4,marginBottom:4},settingsBackText:{color:'#ff3945',fontSize:12,fontWeight:'800',letterSpacing:1},settingsSwitchRow:{flexDirection:'row',alignItems:'center',justifyContent:'space-between',padding:13,backgroundColor:'#0b0b0b',borderWidth:1,borderColor:'#242424',borderRadius:10,marginTop:8},settingsSwitchTitle:{color:'#e8e9eb',fontSize:12,fontWeight:'600',flex:1,marginRight:12},
 settingChoices:{flexDirection:'row',flexWrap:'wrap',gap:8},settingChoice:{borderWidth:1,borderColor:'#222222',borderRadius:8,padding:12,backgroundColor:'#0B0B0B'},settingChoiceActive:{borderColor:'#FF0000',backgroundColor:'#1A0000'},settingChoiceText:{color:muted,fontSize:11},settingChoiceTextActive:{color:'#FF0000',fontWeight:'800'},introOverlay:{position:'absolute',top:0,left:0,right:0,bottom:0,zIndex:99,elevation:99,backgroundColor:'#000000',alignItems:'center',justifyContent:'center'},introKicker:{color:'#d34a55',fontSize:9,letterSpacing:3,marginBottom:28},introAssembly:{width:180,height:180,alignItems:'center',justifyContent:'center'},introPlate:{position:'absolute',backgroundColor:'#FF0000',borderWidth:1,borderColor:'#FF0000',shadowColor:red,shadowOpacity:0.8,shadowRadius:10},introPlateTop:{width:104,height:12,top:22},introPlateBottom:{width:104,height:12,bottom:22},introPlateLeft:{width:12,height:100,left:24},introPlateRight:{width:12,height:100,right:24},introCore:{width:68,height:68,borderRadius:36,borderWidth:2,borderColor:'#ff5663',backgroundColor:'#330000',alignItems:'center',justifyContent:'center',shadowColor:red,shadowOpacity:1,shadowRadius:22},introCoreText:{color:'#ffb0b5',fontSize:34,fontWeight:'900'},introLogo:{color:'#f3f3f5',fontSize:26,fontWeight:'900',letterSpacing:8,marginTop:28},introReady:{color:'#FF0000',fontSize:9,letterSpacing:4,marginTop:10},top:{paddingHorizontal:20,paddingTop:10,paddingBottom:12,borderBottomWidth:1,borderColor:'#1A1A1A',flexDirection:'row',justifyContent:'space-between',alignItems:'center'},kicker:{fontSize:9,letterSpacing:2,color:muted},logo:{fontSize:27,fontWeight:'900',letterSpacing:4,color:'#f0f1f3'},status:{flexDirection:'row',alignItems:'center',gap:7},dot:{width:7,height:7,borderRadius:7,backgroundColor:red},statusText:{fontSize:8,letterSpacing:1,color:muted},body:{padding:16,gap:12},hero:{alignItems:'center',paddingVertical:18,paddingHorizontal:14,borderWidth:1,borderColor:'#1A1A1A',backgroundColor:'#090909',borderRadius:18},overline:{fontSize:9,letterSpacing:2,color:red},orb:{width:196,height:196,borderRadius:100,borderWidth:1,borderColor:'#550000',marginVertical:18,alignItems:'center',justifyContent:'center',backgroundColor:'#080000'},orbInner:{width:158,height:158,borderRadius:80,borderWidth:2,borderColor:'#FF0000',alignItems:'center',justifyContent:'center',backgroundColor:'#100000'},face:{fontSize:43,color:'#cbd0d7',fontWeight:'900'},core:{fontSize:70,color:red},eye:{color:red,fontSize:13,letterSpacing:2,marginTop:8},heroTitle:{fontSize:18,color:'#f2f3f4',fontWeight:'800',letterSpacing:3},sub:{color:muted,fontSize:12,lineHeight:19,textAlign:'center',marginTop:6,marginBottom:4},outline:{borderColor:'#550000',borderWidth:1,padding:12,borderRadius:8,marginTop:12},outlineText:{color:'#FF0000',fontSize:10,letterSpacing:1,textAlign:'center'},grid:{flexDirection:'row',flexWrap:'wrap',gap:10,marginTop:4},action:{width:'47%',flexGrow:1,minHeight:76,backgroundColor:'#0B0B0B',borderWidth:1,borderColor:'#1A1A1A',borderRadius:10,padding:13,justifyContent:'center'},actionTitle:{color:'#e8e9eb',fontWeight:'800',fontSize:11,letterSpacing:1},actionSub:{color:muted,fontSize:10,marginTop:6,lineHeight:15},section:{color:'#f1f2f4',fontSize:18,fontWeight:'800',letterSpacing:2,marginTop:6},groupTitle:{color:'#FF0000',fontSize:10,fontWeight:'800',letterSpacing:1.5,marginTop:18,marginBottom:4},chatBox:{height:390,minHeight:170,backgroundColor:'#090909',borderWidth:1,borderColor:'#1A1A1A',borderRadius:12,padding:10,marginTop:12},chatHistory:{flex:1},chatHistoryContent:{gap:10,paddingBottom:4},bubble:{padding:11,borderRadius:9,borderWidth:1,borderColor:'#222222'},userBubble:{backgroundColor:'#101010',alignSelf:'flex-end',maxWidth:'92%'},botBubble:{backgroundColor:'#111821',alignSelf:'flex-start',maxWidth:'96%'},role:{color:red,fontSize:9,letterSpacing:1,marginBottom:5},message:{color:'#e5e7eb',fontSize:12,lineHeight:18},input:{backgroundColor:'#0B0B0B',borderColor:'#222222',borderWidth:1,borderRadius:9,color:'white',padding:12,minHeight:48,marginTop:10},composerRow:{flexDirection:'row',alignItems:'flex-end',gap:8},composerInput:{flex:1,backgroundColor:'#0B0B0B',borderColor:'#222222',borderWidth:1,borderRadius:12,color:'white',paddingHorizontal:14,paddingVertical:11,minHeight:48,maxHeight:120},micButton:{width:48,height:48,borderRadius:24,borderWidth:1,borderColor:'#8b1823',backgroundColor:'#180306',alignItems:'center',justifyContent:'center'},micButtonActive:{backgroundColor:'#4a0710',borderColor:'#ff3945'},micButtonText:{color:'#ff3945',fontSize:20},sendButton:{width:48,height:48,borderRadius:24,backgroundColor:'#FF0000',alignItems:'center',justifyContent:'center'},sendButtonText:{color:'#FFFFFF',fontSize:23,fontWeight:'900',marginTop:-2},primary:{backgroundColor:'#a91f2a',padding:14,borderRadius:8,alignItems:'center',marginTop:8},primaryText:{color:'white',fontWeight:'900',letterSpacing:2},metricRow:{flexDirection:'row',gap:10,marginTop:14},metric:{flex:1,backgroundColor:'#0B0B0B',padding:14,borderRadius:10,borderWidth:1,borderColor:'#1A1A1A'},metricValue:{color:red,fontSize:28,fontWeight:'900'},metricLabel:{color:muted,fontSize:9,letterSpacing:1,marginTop:4},noteCard:{backgroundColor:'#0B0B0B',padding:12,borderRadius:9,borderWidth:1,borderColor:'#1A1A1A',marginTop:7,flexDirection:'row',alignItems:'center',gap:8},delete:{color:'#FF0000',fontSize:9,fontWeight:'800'},dangerButton:{borderWidth:1,borderColor:'#550000',padding:12,borderRadius:8,marginTop:20},noteText:{color:muted,fontSize:11,lineHeight:19,marginTop:16},sources:{marginTop:12,padding:12,backgroundColor:'#090909',borderWidth:1,borderColor:'#1A1A1A',borderRadius:9,gap:10},sourceTitle:{color:'#FF0000',fontSize:12,fontWeight:'700',marginTop:5},sourceUrl:{color:muted,fontSize:9,marginTop:3},nav:{flexDirection:'row',borderTopWidth:1,borderColor:'#1A1A1A',backgroundColor:'#000000',paddingTop:10},navItem:{flex:1,alignItems:'center',gap:3,paddingHorizontal:2},navIcon:{fontSize:18,lineHeight:22,color:muted},navText:{fontSize:8,letterSpacing:0.6,color:muted,fontWeight:'700'},navLine:{height:2,width:24,backgroundColor:'transparent'},infoCard:{backgroundColor:'#0B0B0B',padding:14,borderRadius:10,borderWidth:1,borderColor:'#1A1A1A',marginTop:8},link:{color:'#FF0000',fontSize:10,fontWeight:'800',marginTop:10},modeButton:{borderWidth:1,borderColor:'#550000',borderRadius:8,padding:11,marginTop:12,alignItems:'center'},modeActive:{backgroundColor:'#1A0000'},modeNote:{backgroundColor:'#0B0B0B',borderWidth:1,borderColor:'#1A1A1A',borderRadius:9,padding:12,marginTop:8},noteText2:{color:muted,fontSize:11,lineHeight:18}
});
