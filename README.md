# VolleyStat

**Voleybol Ve Veleybol** · Amatör kapalı saha 6 × 6 voleybol maçları için Android uygulaması.

Hedef: Kullanıcı maçı telefonla kaydeder ya da galeriden seçer. Sunucu videoyu analiz eder ve iki takımın istatistiklerini çıkarır. Kullanıcı yalnızca modelin emin olamadığı anları doğrular ve gerekirse ralli listesini düzeltir. Maç FIVB kuralıyla oynanmadıysa kullanıcı maç kuralını bir kez seçer.

Bu depo yalnızca Android uygulamasını ve onun arka ucunu içerir. Web sitesi ayrı bir depodadır (`voleybolveveleybol`) ve bu projeyle kod paylaşmaz.

## Bugünkü durum (uygulama 0.11.0, sunucu 0.14.0)

| Parça | Durum |
| --- | --- |
| Android uygulaması (UI Tasarım V1, on ekran) | Var. Ekran çizimleri, gezinme ve sunucuyla uçtan uca akış testli. Kimse uygulamayı gerçek telefonda denemedi. |
| Kamera kaydı (CameraX) ve klip oynatma (Media3) | Var. Kamera kaydı ve sunucudan klip oynatma CI emülatöründe testli. Telefondaki dosyadan klip ve kaydın kopyası yalnız JVM testlerinde denendi (ADR-0122). Gerçek telefonda deneme yok. |
| Video yükleme (parçalı, kaldığı yerden devam, SHA-256) | Çalışıyor, testli. Yükleme uygulama açıkken sürer. Bağlantı koparsa uygulama kendisi yeniden dener. Yükleme bitince analiz kendiliğinden başlar (ADR-0121). |
| Video dosya doğrulaması (ffprobe) | Çalışıyor, sentetik kliplerle testli. Sunucu sahneyi ölçmez. |
| Analiz işi, doğrulama kartları, rapor (API 0.7) | Çalışıyor, testli. Rapor yalnız kullanıcı kararlarından oluşur. |
| Ralli düzeltme ve liste onayı | Var, testli. Kullanıcı kaçan ralliyi ekler, ralliyi böler, iki parçayı birleştirir ve sınırı taşır. Rapor kullanıcı listeyi onaylayana kadar alt sınır verir. Analiz hata verirse ya da hiç ralli bulamazsa kullanıcı maçı uygulamada izlerken rallileri kendisi işaretler (uygulama 0.10.3, sunucu 0.12, ADR-0124). Kimse düzeltmeyi ve işaretlemeyi gerçek maçta denemedi. |
| Maç kuralı | Var, testli. Kullanıcı maçı açarken kuralı seçer ve FIVB kuralı seçili gelir. Sunucu set skorlarını bu kurala göre sayar. Kullanıcı kuralı ralli listesinden de değiştirir. |
| Ralli baseline'ı (`ml/`, hareket enerjisi) | Var. İki eski televizyon videosunda 141 rallinin 6'sını buldu. Sabit kameralı bir maçta hiçbir ralli önermedi. Etiketleri yapay zekâ yazdı ve hiçbir insan doğrulamadı. |
| Sabit kamera bulucusu (`ml/`) | Deney. Sürüm 0.1 tek bir maçın geliştiricinin ayarda kullanmadığı iki setindeki 87 rallinin görüntü ve sesle 76'sını, yalnız görüntüyle 60'ını buldu. Uygulamanın kamerası bugün ses kaydetmez. Kimse paketteki 0.3 sürümünü temiz bir testte ölçmedi, bu yüzden o sürümün temiz sayısı yok. Etiketleri yapay zekâ yazdı ve hiçbir insan doğrulamadı. **Kimse bulucuyu ikinci bir salonda ölçmedi ve sunucu onu kullanmaz.** |
| Eğitilmiş yapay zekâ modeli | **Yok.** Uygulama bugün kendiliğinden istatistik çıkarmaz. Kullanıcı her rallinin kazananını kendisi seçer. |
| Hesaplar ve takımlar (uygulama 0.10, sunucu 0.11) | Var, testli: kayıt, giriş, çıkış, görünen ad, şifre değişikliği ve hesap silme. Uygulama giriş yapmamış kişiye yalnız karşılama, başlangıç, giriş ve kayıt ekranlarını gösterir. Telefon her hesabın maçlarını, kadrolarını ve kayıtlarını ayrı klasörde tutar ve oturumu telefonun anahtar deposundaki bir anahtarla şifreler. Sunucu kayıt kodu olmadan da hesap açar. Operatör kodsuz kaydı `VOLLEYSTAT_SIGNUP=link` ayarıyla kapatabilir. Sunucu sağlık, kayıt, giriş ve bağlantıyı okuma dışındaki her uçta oturum ister ve her maçı yalnız sahibi olan hesaba gösterir. Sunucu kayıt koduyla açılan bir hesabın kişisel videolarına 8 GiB, kodsuz açılan bir hesabınkine 4 GiB ve bütün hesaplarınkine 40 GiB ayırır. Sunucu açık kaldığı bir gün boyunca parça almayan yüklemeyi siler. Uygulama bu retleri sunucunun gönderdiği sayılarla yazar. Sunucu bir maçı hesaba göstermezse uygulama maçı silinmiş saymaz ve kişi maçı yalnız telefondan kaldırabilir. Hesabı olan herkes takım kurar ve takımın kaptanı olur. Bir takımda her zaman 6 as yeri ve 0 ile 6 arasında yedek yeri olur. Kaptan takımın adını, maç gününü, logosunu, yedek yeri sayısını ve üyelerin yerini değiştirir, kaptanlığı devreder ve takımı siler. Sunucu takıma davetle katılmayı ve davetle kaydı kabul eder. Uygulama daveti henüz göstermez ve katılma ekranı taşımaz. Ekip bu ekranları sonraki dilimle ekler. Kimse giriş ve takım ekranlarını gerçek telefonda denemedi. |
| Hesabın maçları yeni bir telefonda (uygulama 0.11, sunucu 0.14) | Var, testli. Kişi başka bir telefonda giriş yapınca ya da uygulamayı yeniden kurunca uygulama hesabın maçlarını ve raporlarını sunucudan alır (ADR-0126). Kişi o telefondan maçı silip kotada yer açar. Kadrolar, oyuncu adları ve telefondaki video dosyaları geri gelmez. Uygulama başka bir telefonda yarım kalan yüklemeyi sürdüremez. Kimse bunu gerçek telefonda denemedi. |
| Veritabanının kopyası ve geri yükleme (sunucu 0.13) | Var, testli. Operatör bir klasör gösterince sunucu her gün bir kopya alır. Kopya videoları içermez. Kimse kopyayı Windows'ta, macOS'ta ve gerçek bir USB diskle denemedi (ADR-0125). |
| HTTPS, bulut | Yok. Sunucu yalnızca geliştirme bilgisayarında çalışır. |

Özellik bazında tam döküm: [docs/GAP_ANALYSIS.md](docs/GAP_ANALYSIS.md). Yapay zekâ planı: [docs/AI_PLAN.md](docs/AI_PLAN.md). Mimari kararlar: [docs/ADR.md](docs/ADR.md).

## Yerel çalıştırma

### Arka uç

Python 3.12+ ve FFmpeg gerekir.

```bash
cd backend
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements-dev.txt
python -m app      # 127.0.0.1:8000, yalnız bu bilgisayardan erişilir
pytest -q          # başka bir terminalde
pytest -q -m slow  # gerçek sunucuyla birkaç dakika süren katılma testleri
```

Sunucuda TLS yoktur. İnternete açmayın. Sunucu kayıt kodu olmadan da hesap açar ve kodsuz hesabın kişisel videolarına 4 GiB ayırır. `python -m app.admin signup-code` komutunun çıkardığı kayıt koduyla açılan hesap 8 GiB alır. Kodsuz kaydı kapatmak için sunucuyu `VOLLEYSTAT_SIGNUP=link python -m app` komutuyla başlatın. Yalnızca sentetik ya da kullanım izni açık test videoları yükleyin.

Bir depolama klasörünü aynı anda tek bir sunucu kullanır. Aynı klasörde ikinci bir `python -m app` başlatırsanız ikinci sunucu bir hata yazar ve çıkar. Operatör komutları (`python -m app.admin`) sunucu çalışırken de çalışır.

Sunucu davet kodlarının özetini bir anahtarla hesaplar. Anahtar depolama klasörünün dışında, `link.key` dosyasında durur. Sunucu bu dosyayı ilk açılışta macOS'ta `~/Library/Application Support/VolleyStat/`, Linux'ta `~/.config/volleystat/` klasöründe oluşturur. Linux'ta `XDG_CONFIG_HOME` değişkeni tam bir yol taşıyorsa sunucu o klasörün altındaki `volleystat/` klasörünü kullanır. `VOLLEYSTAT_LINK_KEY_FILE` değişkeniyle başka bir dosya seçebilirsiniz. Değişkene dosyanın tam yolunu yazın. Sunucu göreli bir yolla ya da depolama klasörünün içindeki bir dosyayla başlamaz. Depolama klasörünü başka bir bilgisayara taşırsanız bu dosyayı da taşıyın. Sunucu dosyayı bulamazsa yeni bir anahtar oluşturur. O andan sonra açık davetlerin 8 karakterlik kodları çalışmaz, uzun anahtarları (`token`) çalışmaya devam eder. Açık davet varsa sunucu günlüğe bir uyarı yazar. Kaptan daveti yenileyince yeni kod çalışır.

`python -m app.admin storage --top` komutu en çok video tutan on hesabı ve sınırlarını listeler. `--top 25` gibi bir sayıyla listeyi uzatabilirsiniz.

#### Yedek ve geri yükleme

Sunucu siz bir klasör gösterene kadar veritabanının günlük kopyasını almaz. O bilgisayarın diski bozulursa bütün hesaplar, takımlar ve maçlar kaybolur. Başka bir diskte bir klasör oluşturun ve klasörün tam yolunu ayara bir kez yazın. macOS'ta:

```bash
mkdir "/Volumes/Yedek/volleystat"
echo 'export VOLLEYSTAT_BACKUP_DIR="/Volumes/Yedek/volleystat"' >> ~/.zprofile
```

Windows PowerShell'de:

```powershell
mkdir "D:\volleystat"
setx VOLLEYSTAT_BACKUP_DIR "D:\volleystat"
```

Sonra yeni bir terminal açın ve sunucuyu `python -m app` komutuyla başlatın. Açık duran terminaller yeni ayarı görmez. Sunucu ilk kopyadan sonra klasörün adını günlüğe yazar.

Sunucu her gün bir kopya alır ve son yedi günün birer kopyasını tutar. Sunucu kopya alırken çalışmayı sürdürür. Sunucu klasörü kendisi oluşturmaz, çünkü takılı olmayan bir diskin klasörü de yok görünür. Disk takılı değilse sunucu bunu günlüğe yazar ve disk gelince kopyayı alır. Disk doluysa sunucu önce veritabanını denetler, sonra en eski kopyadan başlayarak yeni kopyaya yer açar. Sunucu en yeni kopyayı her zaman tutar.

- **Kopyada olanlar:** Hesaplar, takımlar, logolar, maçlar, ralliler, kararlar ve raporların verisi. Kopya şifreli değildir. Diski eline geçiren kişi bu bilgileri okuyabilir.
- **Kopyada olmayanlar:** Videolar, davetler ve davet kodlarının anahtarı (`link.key`). Disk bozulursa videolar kaybolur ve kaptanlar davetlerini yeniler.
- **Silme:** Bir kişi hesabını ya da maçını silince sunucu yeni bir kopya alır ve eski kopyaların hepsini siler. Bu yüzden kopyalar yanlışlıkla silinen bir maçı geri getirmez. Klasör o anda yoksa sunucu bunu unutmaz ve klasör gelince işi tamamlar. Kopyayı başka bir yere elle taşırsanız sunucu o dosyayı silemez.
- **Klasörün yeri:** Diskin kökü yerine diskte açtığınız bir klasörü gösterin. Buluta eşitlenen bir klasör göstermeyin. Böyle bir klasör kişilerin bilgisini internete gönderir ve silinen dosyaların eski sürümlerini saklayabilir. SSD de silinen baytları bir süre tutabilir.
- **Diskin yolu değişirse:** Windows diske başka bir harf verebilir, macOS adın sonuna bir sayı ekleyebilir. Ayara yeni yolu yazın ve sunucuyu yeniden başlatın. Sunucu diski tanırsa kayıtları yeni yola taşır. `status` eski yolu göstermeyi sürdürürse eski yol için `backup --forget` çalıştırın ve diskteki dosyalara dokunmayın.
- **İki disk:** İki diski sırayla takıyorsanız klasörlere farklı adlar verin, örneğin `volleystat-a` ve `volleystat-b`. Sunucu takılı olmayan diskteki eski kopyaları ancak siz o diski takınca siler.

Sunucunun durumunu ve kopyaları şu komutlar gösterir ve yönetir:

```bash
python -m app.admin status
python -m app.admin backup
python -m app.admin backup --to "/yol/klasor"
python -m app.admin backup --forget "/yol/klasor"
```

- `status` sunucunun çalışıp çalışmadığını, eksikleri ve en yeni kopyanın yaşını yazar.
- `backup` hemen bir kopya alır. Komut önce ayardaki klasörü, ayar o terminalde yoksa sunucunun son açılıştaki klasörünü kullanır.
- `backup --to` başka bir klasöre kopya alır. Sunucu bu klasöre her gün kopya almaz, ama her silmeden sonra oradaki kopyayı da yeniler.
- `backup --forget` kaybolan bir diskteki kopyaların kaydını siler. Sunucu o kopyaları artık o yolda aramaz ve onları ancak ayardaki klasörde yeniden görürse temizler. Kaybolan diski sonra bulursanız klasördeki adında `volleystat` geçen bütün dosyaları siz silin.

Sunucunun diski bozulduysa sunucuyu yeni bilgisayara kurun ve ilk açılıştan önce veritabanını geri yükleyin:

```bash
python -m app.admin restore --from "/yol/klasor/volleystat-<tarih>-<kimlik>-<işaret>.sqlite3"
```

En yeni kopyayı seçin. Dosyanın adındaki tarih ve saat UTC'dir. `--from` ile klasörün kendisini verirseniz komut en yeni kopyanın adını yazar ve hiçbir şey yüklemez. Komut yükledikten sonra 0 hesap yazarsa boş bir sunucunun kopyasını seçmiş olabilirsiniz. Klasörde başka bir kimlik taşıyan kopya varsa komut onun adını da yazar.

Eski bir kopyayı yüklediyseniz komut daha yeni tarihli kopyanın yolunu da yazar. Komut bu kopyayı dosyanın yanında, ayardaki kopya klasöründe ve kopyanın bildiği öbür klasörlerde arar. Biri bir şey silene kadar sunucu daha yeni kopyalara dokunmaz ve `status` onları ayrı bir satırda sayar. Takımdan ayrılmak, logoyu değiştirmek ve forma numarasını kaldırmak da silme sayılır. Ondan sonra sunucu bu kopyaları da siler. Daha yeni kopyaya dönmek için ilk silmeden önce sunucuyu durdurun, `volleystat.sqlite3` ile başlayan dosyaları depolama klasöründen başka bir yere taşıyın ve `restore` komutunu o kopyayla çalıştırın. Kişilerin o arada sunucuya yazdıkları bu kopyada yoktur. Sunucunun o arada aldığı kopyalarda silinmiş bilgiler durabilir. Komut böyle bir kopya görürse bunu yazar ve sunucu açılınca o kopyayı siler. Taşıdığınız dosyaları sonra siz silin.

Kopya, veritabanının başka hangi klasörlerde kopyası olduğunu bilir. Komut ayarın göstermediği her klasörün adını yazar ve sunucu geri yüklemeden sonra her birine bir kez bakar. Disk takılı değilse sunucu bunu günlüğe yazar ve disk gelince silinen bilgileri tutan kopyaları siler. O zamana kadar `status` sunucunun o klasöre bakmadığını yazar. İki durumda `backup --to` komutunu o klasör için bir kez siz çalıştırın: Sunucuyu `VOLLEYSTAT_BACKUP_DIR` ayarı olmadan kullanıyorsanız sunucu bu klasörlere bakmaz. Bir klasöre ilk kopyayı geri yüklediğiniz kopyadan sonra aldıysanız kopya o klasörü bilmez.

Komut veritabanını sunucunun depolama klasörüne yükler: `VOLLEYSTAT_STORAGE` klasörüne, ayar boşsa `backend/storage` klasörüne. Komut önce dosyayı denetler ve içinde veritabanı olan bir klasöre dokunmaz. Komut sonunda neyin eksik olduğunu yazar. Herkes yeniden giriş yapar. Videosu kaybolan maçın rallileri ve raporu kalır.

Yalnız veritabanı bozulduysa sunucu açılışta tek satırlık bir hata yazar ve kapanır. `status` komutu da veritabanını okuyamadığını yazar ve ayar o terminalde varsa en yeni kopyanın adını verir. `volleystat.sqlite3` ile başlayan dosyaları depolama klasöründen başka bir yere taşıyın ve `restore` komutunu çalıştırın. Sunucu `media` klasöründeki videoları yeniden kullanır. Yarım kalan yüklemeler dosyaları duruyorsa sürer. Taşıdığınız bozuk dosyaları sonra silin, çünkü sunucu onları silmelerden sonra temizleyemez.

Geri yüklemeyi disk bozulmadan bir kez deneyin. Deneme sunucusuna ayrı bir depolama klasörü verin ve kopya klasörü ayarını boş bırakın. Ayar boşken deneme sunucusu asıl sunucunun kopyalarına dokunmaz. macOS'ta:

```bash
python -m app.admin --storage "/yol/deneme" restore --from "/yol/klasor/volleystat-<tarih>-<kimlik>-<işaret>.sqlite3"
VOLLEYSTAT_BACKUP_DIR= VOLLEYSTAT_STORAGE="/yol/deneme" python -m app --port 8001
```

Denemeden sonra `/yol/deneme` klasörünü silin. Asıl sunucu oradaki bilgileri silmelerden sonra temizleyemez.

#### Disk sınırı ve eski maçlar

Sunucu yeni bir yüklemenin boyutunu ve bitmemiş yüklemelerin henüz gelmeyen baytlarını diskteki boş yerden düşer. Kalan yer 20 GiB'ın altına inecekse sunucu yüklemeyi `507 STORAGE_FULL` ile reddeder. Bir parça boş yeri bu sınırın yarısının altına indirecekse sunucu o parçayı yazmaz. Diskiniz küçükse sınırı GiB olarak değiştirin: `VOLLEYSTAT_DISK_FLOOR_GIB=5 python -m app`.

Sunucuyu 0.8'den 0.9'a yükselttiyseniz önceki maçların hiçbiri bir hesaba bağlı değildir. Uygulama 0.8'in giriş yapmış bir hesapla yüklediği maçlar da buna dahildir. Uygulama bu maçlara erişemez. Uygulama 0.9 böyle bir maçın ekranında hesabın maça erişimi olmadığını yazar ve kişiye maçı yalnız telefondan kaldırmayı önerir. Kişi hesabını silince sunucu bu maçları silmez. Uygulamanın hesap silme ekranı bunu yazar ve kişiye maçın takım adlarını ve tarihini not almasını söyler. Önce `python -m app.admin legacy --list` ile maçları listeleyin. Liste her maçın kimliğini, tarihlerini ve takım adlarını gösterir. Sunucu 0.8 hangi hesabın hangi maçı yüklediğini kaydetmiyordu, bu yüzden maçın kime ait olduğunu takım adlarından ve tarihten siz bulursunuz. Sonra her maçı `python -m app.admin legacy --assign <kullanıcı adı> --match <maç kimliği>` ile o kişinin hesabına bağlayın ya da `python -m app.admin legacy --delete --match <maç kimliği>` ile silin. Sunucuda tek hesap varsa `python -m app.admin legacy --assign <kullanıcı adı> --all` bütün maçları o hesaba bağlar. Birden çok hesap varsa komut `--all` ile hiçbir şeyi değiştirmez. `legacy --delete` komutu `--match` olmadan hiçbir hesaba bağlı olmayan bütün maçları siler.

Sunucu varsayılan olarak analizör olmadan başlar ve analiz isteğine `503 MODEL_NOT_CONFIGURED` yanıtını verir. Analiz, inceleme ve rapor ekranlarını denemek için sunucuyu demo analizörle başlatın:

```bash
python -m app --analyzer demo      # ya da: VOLLEYSTAT_ANALYZER=demo python -m app
```

Demo analizör videonun görüntüsüne bakmaz. Demo analizör ralli aralıklarını yalnızca videonun süresinden uydurur, kazanan ve güven puanı önermez. Sunucu demo analizörün her işini ve raporunu `mock: true` ve `kind: "MOCK"` ile işaretler. Demo çıktısı uydurmadır. Bu çıktı gerçek bir analizin ya da maçın sonucu değildir.

Test klibi üretmek için:

```bash
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 5 -c:v libx264 -pix_fmt yuv420p ornek.mp4
```

### Android

1. `android/` klasörünü Android Studio ile açın (JDK 17, Android SDK 36).
2. Arka ucu `python -m app --analyzer demo` komutuyla başlatın. Emülatör bu sunucuya `10.0.2.2:8000` adresinden ulaşır. USB ile bağlı telefon için önce `adb reverse tcp:8000 tcp:8000` komutunu çalıştırın ve giriş ya da kayıt ekranının altındaki "USB ile bağlı telefon" seçeneğini seçin.
3. Uygulama 0.10 açılışta bir hesap ister ve sunucunun 0.10 sürümüyle ve sonraki sürümleriyle çalışır. Takım uçları 0.10 sürümüyle geldi ve uygulamanın hesap silme ve gizlilik metinleri daha eski bir sunucu için doğru değildir. Sunucu kayıt kodu olmadan da hesap açar. Kayıt koduyla açılan hesap kişisel videoları için 4 GiB yerine 8 GiB alır. Bu hesap için `python -m app.admin signup-code` komutuyla bir kayıt kodu çıkarın, kayıt ekranında Kayıt Kodum Var düğmesine dokunun ve kodu "Kayıt kodu" alanına yazın.
4. `app` modülünün **debug** sürümünü çalıştırın. Release sürümünde sunucu adresi bilerek boştur. Bu yüzden kişi release sürümünde hesap açamaz, giriş yapamaz ve başlangıç ekranını geçemez. Ekip sunucuyu internete açan dilimde release sürümüne bir sunucu adresi verene kadar bu sınır sürer. Uygulama 0.7'nin release sürümü maçları, kadroları ve kamera kayıtlarını telefonda hesapsız tutuyordu. Bu veri telefonda kalır, ama kişi 0.8'den beri release sürümünde veriye uygulamadan ulaşamaz.

Demo analizörle gördüğünüz ralli aralıkları uydurmadır. Uygulama bu veriyi her ekranda DEMO etiketiyle gösterir.

Testler:

```bash
cd android
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug

# Her ekranın görüntüsünü üretir: app/build/outputs/roborazzi/
./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true

# Uygulamanın istemcisini ve ekranlarını çalışan sunucuya karşı sürer.
# Sunucu 127.0.0.1:8000 adresinde demo analizörle ve açık kayıt kapısıyla çalışmalıdır:
# VOLLEYSTAT_SIGNUP=open VOLLEYSTAT_DISK_FLOOR_GIB=1 python -m app --analyzer demo. Testler kendi e2e_ hesaplarını açar ve siler.
# Kota testi 1 GiB'lık bir yükleme bildirir. Bu yüzden sunucunun diskinde en az 2 GiB boş yer olmalıdır.
VOLLEYSTAT_E2E_URL=http://127.0.0.1:8000/v1 VOLLEYSTAT_E2E_VIDEO=/yol/ornek.mp4 \
  ./gradlew :app:testDebugUnitTest --tests '*E2eTest*'

# Analizin ralli bulamadığı maçı baştan sona sürer: analiz, işaretleme, kazananlar, onay ve rapor.
# Bu test duran bir görüntü ve hareket analizörü ister. Önce "pip install -e ml" komutunu çalıştırın, sonra sunucuyu şöyle başlatın:
# VOLLEYSTAT_SIGNUP=open VOLLEYSTAT_DISK_FLOOR_GIB=1 python -m app --analyzer motion-baseline
ffmpeg -f lavfi -i smptebars=size=1280x720:rate=30 -t 100 -c:v libx264 -pix_fmt yuv420p duran.mp4
VOLLEYSTAT_E2E_URL=http://127.0.0.1:8000/v1 VOLLEYSTAT_E2E_STILL_VIDEO=/yol/duran.mp4 \
  ./gradlew :app:testDebugUnitTest --tests '*RallyMarkRealServerTest'

# Emülatörde ya da telefonda: kamera kaydı, klip oynatma ve baştan sona akış.
./gradlew :app:connectedDebugAndroidTest
```

Her PR'da GitHub Actions bu testleri çalıştırır. İş akışı debug APK'yı ve ekran görüntülerini artefakt olarak saklar.

### Ralli baseline'ı ve ölçüm araçları

```bash
cd ml
pip install -e ".[test]"
pytest -q
python -m volleystat_ml segment /yol/video.mp4
```

Baseline'ı sunucuda denemek için `ml` paketini sunucunun ortamına kurun ve sunucuyu `python -m app --analyzer motion-baseline` komutuyla başlatın. Baseline yalnız ralli aralığı önerir. Baseline iki eski televizyon videosundaki 141 rallinin 6'sını buldu: Setlerin büyük bölümünü oyun saydı ve arayı oyundan çoğu yerde ayıramadı. Arka çizginin arkasında sabit duran bir kameranın çektiği maçta hiçbir ralli önermedi. Etiketleri yapay zekâ yazdı ve hiçbir insan doğrulamadı. Ayrıntı: [ml/README.md](ml/README.md).

## Depoya girmeyenler

Depo herkese açıktır. Maç videoları, oyuncu verileri, API anahtarları, veritabanları ve model ağırlıkları commit edilmez (`.gitignore`).

`tools/import_youtube.py` yalnızca indirme ve kullanım hakkı belgelenmiş videolar içindir. Araç `--rights` ile bir lisans ya da yazılı izin referansı ister ve bunu videonun yanına kaydeder. Bir YouTube bağlantısının var olması eğitim hakkı vermez.

## Lisans

VolleyStat kapalı bir ticari ürünün kaynağıdır. `LICENSE` dosyası bütün hakları saklı tutar: Depoyu okuyabilmek kodu kullanma, kopyalama ya da dağıtma hakkı vermez. Ürün yalnız Apache 2.0, MIT ve BSD gibi serbest lisanslı modelleri ve kütüphaneleri kullanır. Kararın gerekçesi ADR-0117'dedir.

## Belgeler

- [docs/GAP_ANALYSIS.md](docs/GAP_ANALYSIS.md): Gereksinim ve kod farkı, sıradaki işler
- [docs/AI_PLAN.md](docs/AI_PLAN.md): Maçı analiz edecek yapay zekâ için plan
- [docs/API_V1.md](docs/API_V1.md): Analiz, doğrulama, ralli düzeltme, maç kuralı, rapor, hesap, erişim, depolama, takım ve katılma sözleşmesi (API 0.14)
- [docs/API.md](docs/API.md): Yükleme ve dosya doğrulama uçları
- [docs/UI_V1_PLAN.md](docs/UI_V1_PLAN.md): UI Tasarım V1 uygulama planı
- [docs/design.md](docs/design.md): Tasarım sistemi
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): Kod ağacı ve test katmanları
- [docs/ADR.md](docs/ADR.md): Mimari karar defteri
