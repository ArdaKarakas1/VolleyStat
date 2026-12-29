# VolleyStat mimari özeti

## Ürün kararı

- Marka Voleybol Ve Veleybol, ürün VolleyStat.
- İstemci Android'dir: Kotlin, Jetpack Compose, Material 3. Web sitesi ayrı depodadır ve bu projeyle kod paylaşmaz.
- Kapsam amatör kapalı saha 6 × 6 maçıdır. Uygulama iki takımı da izler.
- İlk analiz sunucuda, kayıtlı video üzerinde çalışır. Canlı analiz sonraki iştir.
- Kullanıcı yalnız sistemin emin olamadığı kararları verir. Bugün eğitilmiş model yoktur, bu yüzden kullanıcı her rallinin kazananını kendisi seçer (önce inceleme akışı).
- Bu kuralın iki istisnası vardır. Birincisi ralli listesidir: Kullanıcı kaçan ralliyi ekler, birleşmiş ralliyi böler, iki parçayı birleştirir ve bir rallinin sınırını taşır. Kullanıcı sonra listeyi onaylar. Rapor ancak o zaman set skorunu ve takım sayılarını alt sınır işareti olmadan verir. Sayı türü alanları, kullanıcı her sayının türünü seçene kadar alt sınır kalır. Bu kesinlik kullanıcının beyanına dayanır ve sunucu onu doğrulayamaz (ADR-0114). Analiz hata verirse ya da hiç ralli bulamazsa kullanıcı listeyi ilk ralliden başlayarak kendisi kurar (ADR-0124). İkincisi maç kuralıdır: Kullanıcı maçı açarken maçı kaç set alan takımın kazandığını ve setlerin kaç sayıda bittiğini bir kez seçer. Uygulama FIVB kuralını seçili getirir ve sunucu setleri bu kurala göre sayar (ADR-0115).

## Akış

```
Yeni maç → Takımlar → Video kaynağı → Kayıt ya da seçim → Dosya kontrolü → Yükleme
        → Analiz işi → Belirsiz ralliler için kartlar → Kullanıcı kararları → Rapor
        → Ralli listesi düzeltmesi → Skor denetimi ve liste onayı → Onaylı listenin raporu

Analiz ralli bulmadıysa:
Analiz işi → Kişi maçı izler ve rallileri işaretler → Ralli listesi → Skor denetimi ve liste onayı → Rapor
```

Sunucu üç kaydı birbirinden ayrı tutar:

| Kayıt | Kim üretir | Rapora girer mi |
|---|---|---|
| Öneri (`rallies.proposed_*`) | Analizör | Hayır |
| Karar (`review_decisions`) | Kullanıcı | Evet |
| Rapor değeri | Sunucu, kararlardan hesaplar | Rapordur |

Bilinmeyen değer `{"value": null, "status": "UNKNOWN"}` biçimindedir ve hiçbir katman onu `0` yapmaz.

## Kod ağacı

### `android/app`

| Katman | Dosyalar | Görev |
|---|---|---|
| Sunum | `ui/screens/*`, `ui/components/*`, `ui/theme/*`, `VolleyStatApp.kt` | Ekranlar, ortak bileşenler, tema, gezinme grafiği |
| Durum | `AppViewModel.kt` | Tek `ViewModel`. Ekran durumunu `StateFlow` ile yayar. Yükleme, analiz izleme, doğrulama ve rapor işlerini yürütür. Kişinin izlerken yaptığı işaretleri sırayla sunucuya gönderir (ADR-0124). Listeler açılınca hesabın maçlarını sunucudan okur (`refreshMatches`, ADR-0126). |
| Alan | `model/*`, `android/core` | Maç, takım, katılma, iş, kart ve rapor tipleri. `model/Marking.kt` işaretleme ekranının kurallarını, `model/ServerMatches.kt` sunucunun maç listesiyle telefondaki kayıtları birleştiren kuralları saf fonksiyonlarla tutar. Videosu bu telefonda olmayan kaydın `MatchRecord.video` alanı boştur (ADR-0126). `core` modülü Android'den bağımsız skor kurallarını taşır, ama uygulama bu modülü bugün kullanmaz. Set skorunu sunucu maçın kuralıyla sayar (ADR-0115). |
| Veri | `data/ApiClient.kt`, `data/TeamProblem.kt`, `data/LogoCodec.kt`, `data/UploadEngine.kt`, `data/LocalStore.kt`, `data/VideoInspector.kt` | HTTP istemcisi (takım uçları, katılma denemesinin uçları ve davetle kayıt dahil; hiçbir ekran son ikisini henüz kullanmaz), sunucunun takım retlerinin uygulamadaki karşılıkları, takım logosunu telefonda iki kayıplı WebP dosyasına çeviren kod (256 ve 128 piksel), kaldığı yerden süren yükleme (sunucu yüklemeyi kapattıysa yükleme baştan başlar), telefondaki JSON kayıt (sunucudan gelen kopyalar `serverMatches` anahtarında durur), videonun telefonda okunan özellikleri |

Uygulama kamera kaydı için CameraX, klip oynatma için Media3 kullanır. Oynatıcı maçın telefondaki dosyasını, uygulama bu dosyanın sunucudaki video olduğunu gösterebiliyorsa kullanır. Başka her durumda videoyu sunucudan alır (ADR-0122). Uygulama ses kaydetmez. Kadrolardaki oyuncu adları yalnız telefonda durur. Uygulama bir kadrodan sunucuya yalnız forma numarasını gönderir. Takımlarda ise sunucu her üyenin kendi hesabına verdiği görünen adı, takımdaki forma numarasını ve as ya da yedek yerini tutar (B4).

### `backend/app`

| Dosya | Görev |
|---|---|
| `main.py` | FastAPI uygulaması, maç ve yükleme uçları, hesabın maç listesi (`GET /v1/matches`, ADR-0126), hata zarfı |
| `access.py` | Erişim: her nesneyi maçına çözer, maçın sahibini denetler (`404` ve `403 NOT_A_MEMBER`), takımın üyesini ve kaptanını denetler (`404 TEAM_NOT_FOUND`, `403 NOT_A_MEMBER`, `403 CAPTAIN_ONLY`), yazma işleminde oturumu yeniden okur. Maç listesi hiçbir nesneyi adlandırmaz ve maçları aynı kuralla seçer |
| `teams.py` | Takım uçları: kurma (sunucu takımın ilk davetini de oluşturur), okuma, ayarlar, as ve yedek yerleri, forma numarası, üye çıkarma (kaptan isterse sunucu daveti de yeniler) ve ayrılma, engeller, yeni üyelerin görüldüğü an, kaptanlık devri, logo ve takım silme. Sınırlar: 20 takımın üyeliği, 3 takımın kaptanlığı ve günde 3 kurulum |
| `seats.py` | Katılma motoru: boş yeri kimin hangi sırayla aldığına karar verir. Motor yeri 10 saniye ayırır, sonraki kişileri sıraya alır, boşalan yeri sıranın başına önerir ve süresi dolan denemeleri kapatır (`settle`). Takımlar ve açık maçlar aynı kuralları kullanır. Motor kaptanın yedek yeri sayısını ya da üyelerin yerini değiştiren isteğini de denetler. Motor saati ve belleği okumaz, zamanı ve yoldaki istekleri değer olarak alır |
| `jointypes.py` | Katılmanın süreleri ve sınırları (`JoinSettings`) ile motor ve bellek arasında gidip gelen değerler |
| `joinlive.py` | Katılmanın bellekteki yanı: isteğin geldiği an, takımın yayınlanan son durumu, bekleyen yoklamalar, sıradaki kişilerin son isteği, yoklamaların oturum önbelleği, duruş ve sessizlikten sonraki ek süre, süresi dolan denemeleri arayan iş parçacığı |
| `joins.py` | Katılma uçları: bağlantıyı okuma, kaptanın daveti ve canlı görünümü, katılma isteği, yoklama, öneriyi alma, karar ve vazgeçme. Yanıtların biçimi de buradadır |
| `links.py` | Davet bağlantıları: anahtar ve kod üretimi, özetleri, süre ve kapanma, davetle açılan hesapların sınırları. Sunucu kodun özetini `link.key` dosyasındaki anahtarla hesaplar. Dosya depolama klasörünün dışında durur (`VOLLEYSTAT_LINK_KEY_FILE`) |
| `writerlock.py` | Yazma sırası: sürecin yazma işlemlerini sıra numarası aldıkları düzende çalıştırır. İç içe yazma işlemini ve olay döngüsünde yazmayı reddeder |
| `bodylimit.py` | JSON gövdesinin sınırları. Sunucu 64 KiB'tan büyük gövdeye `413 PAYLOAD_TOO_LARGE`, istemcinin 5 saniyede tamamlamadığı `ack` ya da karar gövdesine `408 BODY_TIMEOUT` döner |
| `logo.py` | Takım logosunun denetimi: basit kayıplı WebP dosyasının başlıklarını pikselleri çözmeden okur. Büyük resim en çok 256 piksel ve 36 KiB, küçük resim en çok 128 piksel ve 8 KiB olur |
| `quotas.py` | Kişisel kota, sunucunun kişisel video havuzu ve boş disk sınırı (`VOLLEYSTAT_DISK_FLOOR_GIB`) |
| `sweep.py` | Dakikalık tarama. Tarama 24 saat önce kapanan katılma denemelerini, 30 gün önce kapanan davetleri ve 7 günlük kayıt notlarını siler. Tarama son dokunuştan sonra sunucunun açık kaldığı toplam bir gün boyunca parça almayan yüklemeyi ve aynı süre boyunca bitmeyen doğrulamayı kapatır. Tarama sunucunun kapalı kaldığı süreyi saymaz. Sunucu açık kaldığı süreyi takvim saatine bakmadan kendi sayacıyla sayar: toplamı her taramada ve kapanırken yazar (`server_clock.uptime`), iki yazma arasındaki süreyi monoton saatten okur, üç dakikadan uzun bir arayı saymaz ve açılınca son toplamdan devam eder. Her dokunuş ve her doğrulama başlangıcı o anki toplamı taşır (`touched_uptime`, `finalize_started_uptime`). Uçlar toplamı çalışan taramadan okur. Sunucu doğrulamanın 15 dakikasını da bu toplamla ölçer. Tarama açılışta kayıtlı toplamı okurken önceki sunucu süreçlerinin bıraktığı doğrulamaların anahtarlarını siler. Uçlar anahtarsız bir doğrulamayı hemen terk edilmiş sayar |
| `storagelock.py` | Bir depolama klasöründe tek sunucu: Sunucu çalıştığı sürece klasördeki `server.lock` dosyasını kilitler. Aynı klasörde açılan ikinci sunucu bir hata yazar ve port açmadan çıkar. İşletim sistemi süreç bitince kilidi bırakır. `restore` komutu aynı kilidi veritabanını kurarken tutar. Kopya alan ya da silen süreç ikinci bir dosyayı (`backup.lock`) kilitler |
| `backup.py` | Veritabanının kopyaları (ADR-0125). Operatör `VOLLEYSTAT_BACKUP_DIR` ile bir klasör gösterirse bir iş parçacığı her gün bir kopya alır ve son yedi günün birer kopyasını tutar. Her silme veritabanına yeni bir işaret ekler (`db.DELETIONS`) ve her kopya o ana kadarki işaretleri taşır. Son işareti taşımayan kopya bir silmeden öncesine aittir: Sunucu yeni bir kopya alır, onu denetler ve sonra eskileri siler. Geri yüklemeden sonra sunucu biri bir şey silene kadar daha yeni kopyalara dokunmaz ve kopyanın bildiği her klasöre bir kez bakar. Sunucu her klasörü, orada başlayan yarım dosya dahil, veritabanında tutar. Modül başındaki açıklama olayların sırasını ve her adımdaki bir çökmenin bıraktığını yazar. `restore` boş bir depolama klasörünün veritabanını bir kopyadan kurar |
| `deletion.py` | Yüklemelerin ve videoların dosya yolları, bir maçın satırlarını ve dosyalarını silen ortak kod, bir takımın satırlarını davetleri ve katılma denemeleriyle silen kod ve hesap silmenin takım adımı (kaptanlığı en önce katılan öteki üyeye verir, başka üyesi olmayan takımı siler) |
| `media.py` | ffprobe ile dosya doğrulaması. Sunucu kapsayıcıya, video akışına ve dosyanın sonunun okunabilirliğine bakar. Sunucu görüntünün içeriğini ölçmez. |
| `db.py` | SQLite şeması ve bağlantı. Her yazma işlemi yazma sırasından geçer. Bağlantı COMMIT'ten sonra yapılacak işleri taşır ve duruştan sonraki ek süreyi yazma işleminden önce verir |
| `jobs.py` | Analiz işi, işçi iş parçacığı, durum makinesi, iptal ve kurtarma |
| `analyzers/` | Analizör arayüzü ve kayıt defteri: `demo` (`MOCK`), `motion-baseline` (`BASELINE`) |
| `review.py` | Ralliler, inceleme kartları, kararlar, geri alma, denetim kaydı |
| `corrections.py` | Ralli listesinin düzeltmeleri (ekleme, taşıma, bölme, birleştirme) ve liste onayı |
| `report.py` | Kararlardan rapor üreten saf fonksiyon |
| `content.py` | Videoyu `Range` isteğiyle sunma |
| `accounts.py` | Hesaplar: kayıt (bağlantı ve kod olmadan yapılan kayıt varsayılan olarak açıktır, `VOLLEYSTAT_SIGNUP=link` onu kapatır; davet her iki ayarda da hesap açar), giriş, oturum (`current_user`), şifre özeti havuzu, deneme sınırı, sınırlayıcının ayırma kuralı (`reserve`, `release`), `/v1/me` uçları, hesap silme |
| `admin.py` | Operatör komutları: kayıt kodu, geçici şifre, hiçbir hesaba bağlı olmayan maçlar (`python -m app.admin legacy`), en çok video tutan hesapların listesi (`python -m app.admin storage --top`), veritabanının kopyası (`backup`), geri yükleme (`restore`) ve sunucunun durumu (`status`). Komut çalışan sunucunun kopya klasörünü ve disk sınırını sunucunun açılışta yazdığı `server_run` satırından okur |
| `wordlists/` | Yaygın şifre listesi ve lisansı |

Sunucu yalnız geliştirme bilgisayarında çalışır. Sunucu dört uçta oturum istemez: sağlık, kayıt, giriş ve bağlantıyı okuma (`POST /v1/links/resolve`). Öteki her uç oturum ister. Sunucuda TLS yoktur. Sunucu `127.0.0.1` adresini dinler.

Bir depolama klasöründe tek bir sunucu süreci çalışır. Yazma sırası, takımların yayınlanan son durumu ve bekleyen yoklamalar o sürecin belleğindedir. İkinci bir süreç bu belleği göremez, bu yüzden operatör sunucuyu tek bir süreçle başlatır (`python -m app`). `server.lock` aynı klasördeki ikinci sunucuyu açılışta durdurur. Operatör komutları bu kilidi almadan veritabanını okur ve yazar. Veritabanı asıl kaydı tutar: Sunucu yeniden başlayınca denemeleri ve süreleri oradan okur.

Yüklenen her dosya `storage/media/<uploadId>.bin` adında tek bir dosyadır. Tamamlama adımı dosyayı taşımaz, video kaydı aynı dosyayı gösterir.

### `ml`

`volleystat_ml` paketi ilk gerçek analiz bileşenini ve ölçüm araçlarını taşır: hareket enerjisinden ralli aralığı öneren bölümleyici, ralli sınırı metrikleri, kazanan ölçümü ve kalibrasyon, resmi maç sonucuyla ve Data Volley dosyasıyla karşılaştırma, etiket denetimi, maç grubuna göre ayrım ve sızıntı denetimi. Paket yalnız numpy ve ffmpeg ister. Ayrıntı `ml/README.md` ve `docs/AI_PLAN.md` dosyalarındadır.

## Analizör türleri

| Tür | Anlam | Bugün |
|---|---|---|
| `MOCK` | Uydurma çıktı. Yalnız arayüz ve test içindir. Sunucu işi ve raporu `mock: true` ile işaretler. | `demo` |
| `BASELINE` | Eğitim görmemiş gerçek algoritma. Hiçbir kapıda ölçümü yok. | `motion-baseline` |
| `MODEL` | Ölçümü kayıtlı eğitilmiş model | Yok |

Analizör seçilmeyen sunucu analiz isteğine `503 MODEL_NOT_CONFIGURED` döner.

## Test katmanları

| Katman | Nerede çalışır | Neyi kanıtlar |
|---|---|---|
| Arka uç `pytest` | Her yerde | API sözleşmesi, iş durumları, kartlar, rapor kuralları, dosya doğrulaması. CI bu testleri iki işe böler ve işleri aynı anda çalıştırır (`--part 1/2` ve `--part 2/2`). Her test bu iki işten yalnız birinde çalışır. |
| Arka uç `pytest -m slow` | Her yerde | Gerçek sunucu bir süre durunca ya da çok istek alınca katılmanın sırası ve süreleri. Normal koşu bu testleri atlar, CI ayrı bir işte çalıştırır. |
| `ml` `pytest` | Her yerde | Bölümleyicinin tesisatı, metrikler, etiket ve ayrım kuralları. Gerçek maçta doğruluk ölçmez. |
| Android JVM testleri | Her yerde | Yükleme motoru, yerel kayıt, gezinme, her ekranın çizimi (ekran görüntüsü) |
| İstemci ve sunucu uçtan uca | Sunucu açıkken | Uygulamanın istemcisi ve ekranları gerçek sunucuyla çalışır |
| Cihaz testleri | Emülatör ya da telefon | Kamera kaydı, telefondaki dosyadan ve sunucudan klip oynatma, baştan sona akış |

## Sürüm kapıları

- Eğitilmiş model yok. G0–G8 kapılarının hepsi `NOT_MEASURED` durumundadır. Ralli baseline'ının iki ölçümü iki eski televizyon videosundan ve sabit kameralı bir maçtan gelir. Baseline o maçta hiçbir ralli önermedi. Yapay zekâ bütün etiketleri yazdı ve hiçbir insan onları doğrulamadı (`ml/README.md`).
- Video yükleme hakkı beyanı eğitim izninden ayrıdır. Eğitim izni varsayılan olarak kapalıdır ve sunucu bugün `allowTraining: true` isteğini reddeder.
- Sunucu üretim hizmeti değildir: TLS, nesne depolama, iş kuyruğu ve GPU işçisi yok.
- Ekip videoları maç bazında ayırır. Aynı maçın kareleri eğitim ve test kümelerine birlikte girmez.
