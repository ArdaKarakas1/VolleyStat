# volleystat_ml

Bu paket VolleyStat'ın mock olmayan ilk analiz bileşenini ve o bileşeni ölçecek araçları içerir. Paket iki ralli bulucu sunar. Varsayılan bulucu hareket enerjisine dayanan bir sezgisel algoritmadır (baseline). İkinci bulucu arka çizginin arkasında sabit duran bir kamera için yazılmış bir deneydir. İki bulucu da elle yazılmış kurallardan oluşur ve eğitilmiş bir model içermez.

Geliştirici varsayılan bulucuyu iki çekim biçiminde ölçtü. Bulucu iki eski televizyon videosunda (dönen yan kamera, kesmeler, tekrarlar) 141 rallinin 6'sını buldu. Arka çizginin arkasında sabit duran bir kameranın çektiği tek maçta hiçbir ralli önermedi. Deneysel bulucunun 0.1 sürümü o maçın kapalı tutulan iki setinde görüntü ve sesle 87 rallinin 76'sını buldu ve 88 öneri verdi. Yalnız görüntüyle 60 ralli buldu ve uygulamanın kamerası bugün ses kaydetmez. Paketteki 0.3 sürümü kötü çekilmiş kopyalarda çok daha fazla ralli buldu. Kimse o sürümü temiz bir testte ölçmedi, bu yüzden 0.3'ün temiz sayısı yok.

Bütün etiketleri yapay zekâ yazdı ve hiçbir insan doğrulamadı. Tek bir maç başka bir salon hakkında bilgi vermez. Kimse iki bulucuyu da ürünün kendi çektiği bir videoda ölçmedi. "Doğruluk durumu" bölümü sonuçları ve sınırlarını anlatır.

## Paketin parçaları

| Dosya | Görev |
|---|---|
| `volleystat_ml/segmenter.py` | Segmenter videodaki hareket enerjisinden ralli aralığı önerir. Bu modül paketin varsayılan bulucusudur. |
| `volleystat_ml/fixed_camera/` | Bu alt paket sabit kamera için yazılmış deneysel bulucudur. Bulucu oyuncuların üstünde uçan topu, servisten önceki duruşu ve hakemin düdüğünü arar. |
| `volleystat_ml/metrics.py` | Bu modül tahmin aralıklarını gold aralıklarla karşılaştırır. |
| `volleystat_ml/winner.py` | Bu modül bir kazanan bileşeninin önerilerini gold kazananlarla karşılaştırır: seçici precision, otomatik kapsama, kalibrasyon ve G3 hedefleriyle karşılaştırma. Depoda kazanan öneren bir bileşen yoktur. |
| `volleystat_ml/agreement.py` | Bu modül iki anotatörün aynı videolara verdiği etiketleri karşılaştırır: ralli sınırı, kazanan taraf ve servis tarafı. |
| `volleystat_ml/official.py` | Bu modül bir videodaki rallileri maçın yayımlanmış resmi sonucuyla karşılaştırır: set başına ralli adedi, takım başına kazanılan ralli ve kazananların sırası. |
| `volleystat_ml/scout.py` | Bu modül bir Data Volley maç dosyasını (`.dvw`) okur ve oyunun kurallarına göre denetler: ralliler, videodaki zamanları, kazananlar ve servis atan taraflar. Modül hiçbir adı tutmaz. |
| `volleystat_ml/scout_check.py` | Bu modül bir videodaki rallileri o maçın Data Volley dosyasıyla ralli ralli karşılaştırır. |
| `volleystat_ml/labels.py` | Bu modül etiket dosyasını V3 şemasına ve alan kurallarına göre denetler. |
| `volleystat_ml/splits.py` | Bu modül videoları maç grubuna göre train, validation ve test kümelerine ayırır, sızıntı arar ve kilit manifestini yazar. |
| `volleystat_ml/cli.py` | Bu modül on alt komutu çalıştırır. |
| `schemas/` | Bu klasör devir paketindeki şemanın ve üç CSV şablonunun değişmemiş kopyalarını tutar. Klasördeki `OFFICIAL_RESULT_V1.json` şeması bu depoya aittir ve devir paketinde yer almaz. |
| `measurements/` | Bu klasör iki ölçümün referans etiketlerini, maç ya da set skorlarını ve komutlarını tutar: iki televizyon maçı ve sabit kameralı bir maç. Klasör video içermez. |
| `tests/` | Bu klasör testleri tutar. Testler sentetik klipleri, uydurma dosyaları ve iki ölçümün etiket dosyalarını okur. |

Arka uç bu paketi `backend/app/analyzers/motion_baseline.py` adaptörü üzerinden kullanır. Adaptör yalnız varsayılan bulucuyu çağırır. Sunucu deneysel bulucuyu çalıştırmaz.

## Baseline ne yapar

Segmenter tek bir varsayıma dayanır: Görüntü ralli sırasında çok, ralli aralarında az değişir. Segmenter şu adımları izler:

1. Segmenter videoyu `ffmpeg` ile çözer. `ffmpeg` kareleri saniyede 5 kareye ve 96x54 gri tona indirir ve bir boru (pipe) üzerinden gönderir.
2. Segmenter art arda gelen iki kare arasındaki ortalama mutlak piksel farkını hesaplar. Bu değer o anın hareket enerjisidir.
3. Segmenter enerji dizisini 1 saniyelik medyan filtresiyle yumuşatır.
4. Segmenter eşiği klibin kendi enerji dağılımından çıkarır (logaritmik ölçekte Otsu yöntemi). Eşik enerjiyi durgun ve hareketli olmak üzere iki düzeye ayırır.
5. Segmenter histerezis uygular: Çıkış düzeyinin üstünde kalan art arda örnekler, içlerinden en az biri giriş düzeyine ulaşırsa bir aralık oluşturur.
6. Segmenter aralarında 1500 ms'den kısa boşluk kalan aralıkları birleştirir ve 2000 ms'den kısa aralıkları atar.
7. Segmenter kalan aralıkları milisaniye cinsinden döndürür.

Aralıklar oynatıcının gösterdiği zaman çizgisindedir: 0, videonun ilk karesidir. Kapsayıcının başlangıç zamanı ve görüntüden önce başlayan ses aralıkları kaydırmaz. Sonuçtaki `durationMs` değeri kapsayıcının süresidir. Kapsayıcı 0'dan başlamıyorsa ya da ses görüntüden uzun sürüyorsa bu değer görüntünün süresinden büyük olur.

Farkı tam olarak sıfır çıkan bir örnek iki ayrı şey anlatabilir ve enerji bu ikisini ayıramaz. Örnek bir kopya kare olabilir: Zaman damgalarındaki bir boşluk, donmuş bir görüntü ve kaynak kare hızının üstündeki bir örnekleme kopya kare üretir. Örnek tamamen durağan bir görüntünün dinlenme anı da olabilir. Segmenter önce birinci okumayı dener, çünkü gerçek bir kamera görüntüsü hiçbir zaman tam olarak durmaz. Bu okumada segmenter sıfır örnekleri düzey kestiriminin dışında tutar ve durgun süre sayar. Hareket eden örnekler dinlenme ve ralli olarak ayrılıyorsa segmenter bu sonucu döndürür. Ayrılmıyorsa segmenter ikinci okumaya geçer ve en az bir medyan penceresi kadar süren sıfır bölümlerini durgun düzey sayar. Tek tek gelen sıfır örnekler iki okumada da düzey kestirimine girmez.

`ffmpeg` kesik ya da kısmen bozuk bir dosyada hata mesajı yazar ve yine de `0` koduyla çıkar. `ffmpeg` bir hata mesajı yazdıysa segmenter videoyu sonuna kadar okumadığını kabul eder ve `DecodeError` fırlatır. Segmenter okuyabildiği bölüm için aralık döndürmez, çünkü o aralıklar videonun tamamının sonucu gibi görünür.

Segmenter kareleri 32'lik parçalar hâlinde okur ve videonun tamamını belleğe almaz. Segmenter ilerlemeyi işlediği kare sayısı ve beklediği kare sayısı olarak bildirir. `ffmpeg` mesajlarını bir geçici dosyaya yazar, böylece dolan bir hata borusu çözücüyü durdurmaz. Segmenter hata ya da iptal durumunda `ffmpeg` sürecini öldürür ve sürecin bitmesini bekler.

Enerji iki düzeye net ayrılmıyorsa segmenter tahmin yürütmez ve boş liste döndürür. Sonucun `status` alanı nedeni söyler:

| `status` | Anlam |
|---|---|
| `OK` | Segmenter en az bir aralık buldu. |
| `NO_SEPARATION` | Enerji iki ayrı düzeye ayrılmadı. Durağan bir klip, baştan sona hareketli bir klip ya da çok zayıf bir hareket bu sonucu verir. Yalnız dinlenme gürültüsü taşıyan ve kaynak kare hızının üstünde örneklenen bir klip de bu sonucu verir. |
| `TOO_SHORT` | Klip iki düzeyi kestirmeye yetecek kadar örnek içermiyor. |
| `ONLY_SHORT_RUNS` | İki düzey var, ama her hareketli bölüm `min_rally_ms` değerinden kısa sürüyor. |

Segmenter topu, sahayı, fileyi ve skoru tanımaz. Segmenter bu yüzden kazanan önermez ve güven değeri üretmez. Her öneri `proposedWinner: "UNKNOWN"`, `confidence: null` ve `uncertaintyReasons: ["NO_WINNER_MODEL"]` değerlerini taşır.

Çıktıdaki `energy` alanı iki düzeyin ham enerji değerini ve oranını verir. Bu sayılar parametre ayarlayan kişiye yardım eder. Hiçbir ekran bu sayıları güven puanı olarak göstermemelidir.

## Doğruluk durumu

Bu depoda gerçek maç görüntüsü yoktur. Testler `ffmpeg` programının `lavfi` kaynaklarından ürettiği sentetik klipleri kullanır. Birinci klipte beyaz bir kutu mavi bir zeminde önceden belirli saniyelerde hareket eder ve kalan sürede durur. İkinci klip durağan ve hareketli test desenlerini aynı saniyelerde art arda dizer. Test düzeneği birinci klipten beş klip daha türetir: yarıda kestiği bir kopya, ortasını bozduğu bir kopya, beş saniyelik karesini çıkardığı bir kopya, kapsayıcısını 5. saniyede başlattığı bir kopya ve sesini görüntüden 2 saniye önce başlattığı bir kopya. Deneysel bulucunun testleri çizilmiş bir salon kullanır: altı blok oyuncuların, küçük bir kare topun, tonlar düdüğün yerini tutar.

Sentetik testler yalnızca tesisatın çalıştığını kanıtlar. Testler şunları gösterir:

- Kod videoyu çözer, enerjiyi hesaplar ve sınırlarını testin bildiği yapay bir sinyalde aralıkları bulur.
- Segmenter hareketsiz klipte ve baştan sona hareketli klipte aralık uydurmaz.
- Segmenter `ffmpeg` programının sonuna kadar çözemediği videoyu reddeder.
- Segmenter zaman damgası boşluğunu durgun düzey saymaz ve aralıkları videonun ilk karesinden sayar.
- Segmenter tamamen durağan bir dinlenme görüntüsünü durgun düzey sayar ve tek tek gelen kopya kareleri ikinci bir düzey saymaz.
- Segmenter ilerlemeyi gerçek kare sayısıyla bildirir, `ffmpeg` sürecini her durumda kapatır ve videoyu belleğe yığmaz.
- Deneysel bulucu çizilmiş salonda dondurulmuş 0.3 sürümünün önerilerini milisaniyesine kadar verir ve eksik girdide ya da bozuk dosyada açık bir hatayla durur.
- Deneysel bulucu çizilmiş salonun sallanan, titreyen ve grenli kopyalarında aynı rallileri bulur. Kameranın önünden geçen bir kişi ve ayağa sert bir çarpma oyuncuların üstündeki boş payı değiştirmez. Bulucu ayağın yerinin değiştiğini fark eder ve iki yeri ayrı işler. Bulucu dönen kamerayı, kesmeyi, çok grenli görüntüyü ve üstte boş yer bırakmayan kadrajı kendi durum koduyla reddeder.
- Metrik, uyum, resmi sonuç, Data Volley, etiket ve küme araçları kendi kurallarını uygular.

Testler algoritmanın gerçek bir voleybol maçında ralli bulduğunu göstermez. Sentetik kliplerden çıkan sayılar gerçek maç hakkında bilgi taşımaz.

### İlk ölçüm: iki televizyon maçı

Geliştirici 23 Aralık 2026'da baseline'ı (sürüm 0.2, varsayılan parametreler) iki eski televizyon videosunda çalıştırdı ve önerileri ralli etiketleriyle karşılaştırdı. Bu ölçümün üç sınırı var:

- Videolarda yan taraftaki kamera oyunu dönerek izler. Yayın sahneyi keser ve rallileri tekrar gösterir. Ürün ise arka çizginin arkasında sabit duran bir telefonun videosunu işler. Aşağıdaki sayılar o çekim hakkında bilgi vermez.
- Etiketleri, ikinci okumayı ve sonucun denetimini yapay zekâ yaptı. Hiçbir insan onları doğrulamadı. Bu belge bu yüzden onlara "referans etiket" der ve "gold" sözcüğünü insan onaylı etikete saklar.
- G0–G8 kapıları `NOT_MEASURED` kalır, çünkü plan kilitli bir test kümesi, iki anotatör ve ürünün çekim biçiminde video ister.

Tablo set başına ham sayıları verir. Ölçüm bir öneriyi, başlangıcı ve bitişi rallinin sınırlarından ayrı ayrı en çok 1 saniye uzaktaysa bulunan ralli sayar.

| Set | Referans ralli | Öneri | Bulunan | Birden çok ralliye dokunan öneri | Hiçbir ralliye dokunmayan öneri |
|---|---|---|---|---|---|
| 2009, 1. set | 37 | 32 | 1 | 6 | 5 |
| 2009, 2. set | 46 | 42 | 3 | 13 | 11 |
| 2009, 3. set (dosyada kalan bölüm) | 18 | 17 | 0 | 4 | 5 |
| 2010, 3. set | 40 | 45 | 2 | 7 | 13 |
| Toplam | 141 | 136 | 6 | 30 | 34 |

Her referans ralliye en az bir öneri dokunur, ama bu temas baseline'ın ralliyi gördüğünü göstermez. Dört set 3926 saniye sürer. Öneriler bu sürenin 3384 saniyesini, referans ralliler 1242 saniyesini kaplar. Önerilerin medyan süresi 20,5 saniye, rallilerin medyan süresi 6,8 saniyedir. Baseline setlerin büyük bölümünü oyun saydı ve arayı oyundan çoğu yerde ayıramadı.

Baseline üç tür hata yaptı:

- **Sınır:** Rallilerin neredeyse hepsinde en az bir sınır yanlış yerdeydi. 72 öneri tek bir ralliye dokundu. Bunların 46'sı ralliden 1 saniyeden çok önce başladı ve 50'si ralliden 1 saniyeden çok sonra bitti.
- **Birleşme:** 30 öneri art arda gelen rallileri tek aralıkta topladı.
- **Fazla öneri:** 34 öneri set içinde, takımların ralli oynamadığı anlarda çıktı. 2009'da 68, 2010'da 65 öneri de hiçbir sete dokunmadı.

Geliştirici parametreleri deneme için 2009'un 1. setine ayarladı. Baseline bu ayarla 2009'un 2. setinde 102 öneriyle 46 rallinin 14'ünü, 3. setinde 36 öneriyle 18 rallinin 4'ünü ve 2010'un 3. setinde 102 öneriyle 40 rallinin 2'sini buldu. Ayar başka maçta kazanç getirmedi ve öneri sayısını ralli sayısının en az iki katına çıkardı, bu yüzden pakete girmedi.

`check-result` etiketi olan üç sette resmi sayıya yakın adetler gösterdi: 37 sayıya karşı 32, 46'ya karşı 41, 40'a karşı 44. Baseline aynı setlerde yalnız 1, 3 ve 2 ralli buldu. Komut yaptığı her karşılaştırmada fark bildirdi. Farkın küçük olması analizin iyi olduğunu göstermez.

Etiketler, videoların adresleri ve aynı sayıları veren komutlar `measurements/tv_2009_2010/README.md` dosyasındadır. `docs/AI_PLAN.md` geliştiricinin ses ve kamera sinyalleriyle yaptığı ayrı denemeyi anlatır (bölüm 3, "Ön deneme").

### İkinci ölçüm: sabit kameralı bir maç

Geliştirici 23 ve 24 Aralık 2026'da iki bulucuyu arka çizginin arkasında sabit duran bir kameranın çektiği bir maçta ölçtü. Video archive.org'dan gelir, 115 dakika sürer ve dört seti gösterir. Yapay zekâ 175 rallinin etiketini yazdı ve hiçbir insan onları doğrulamadı. Geliştirici deneysel bulucunun 0.1 sürümünü 1. ve 2. setle (88 ralli) kurdu, dondurdu ve 3. ve 4. sette (87 ralli) bir kez denedi. 28 ve 29 Aralık 2026'da sürüm 0.2'yi ve 0.3'ü yine 1. ve 2. setle ve o bölümün bozulmuş kopyalarıyla kurdu, dondurdu ve aynı 87 rallide çalıştırdı.

| Bulucu | Girdi | Kapalı setler (87 ralli): bulunan | Setlerin içindeki öneri | F1 (setlerin içi) | F1 (aralar dahil) |
|---|---|---|---|---|---|
| `ball-in-the-air` 0.1 (deney) | görüntü ve ses | 76 | 88 | 0,869 | 0,869 |
| `ball-in-the-air` 0.1 (deney) | yalnız görüntü | 60 | 83 | 0,706 | 0,674 |
| `ball-in-the-air` 0.1 (deney) | yalnız ses | 48 | 88 | 0,549 | 0,549 |
| `ball-in-the-air` 0.3 (deney, temiz test değil) | görüntü ve ses | 76 | 87 | 0,874 | 0,854 |
| `ball-in-the-air` 0.3 (deney, temiz test değil) | yalnız görüntü | 66 | 89 | 0,750 | 0,729 |
| `ball-in-the-air` 0.3 (deney, temiz test değil) | yalnız ses | 44 | 86 | 0,509 | 0,509 |
| `motion-baseline` 0.2 (varsayılan) | görüntü | 0 | 0 | yok, bulucu öneri vermedi | yok |

Ölçüm televizyon maçlarındaki kuralı kullanır: Başlangıç ve bitiş ayrı ayrı en çok 1 saniye kayabilir. İlk F1 yalnız setlerin içindeki önerileri, ikinci F1 set arasındaki önerileri de sayar. Bu tablonun sınırları şunlardır:

- **Tek maç:** Salon, kamera, hakem ve takımlar dört sette de aynıdır. Sürüm 0.1 görüntü ve sesle geliştirme setlerinde 88 rallinin 86'sını, aynı maçın kapalı setlerinde 87 rallinin 76'sını buldu. Başka bir salonda kayıp daha büyük olabilir.
- **Sürüm 0.3'ün temiz sayısı yok:** Geliştirici sürüm 0.2'yi ve 0.3'ü yazmadan önce sürüm 0.1'in 3. ve 4. setteki yanlışlarını okudu. Bu iki sürümün o setlerdeki sayıları bu yüzden bir test sonucu olmaz. Temiz bir sayı ikinci bir maç ister.
- **Kötü çekilmiş kopyalar:** Geliştirici aynı maçın görüntüsünü ve sesini bozdu ve sürüm 0.1 ile 0.3'ü bu kopyalarda da çalıştırdı. 3. ve 4. sette görüntü ve sesle bulunan ralli sallanan kamerada 43'ten 79'a, karanlık ve grenli görüntüde 48'den 77'ye, titreyen parlaklıkta 62'den 77'ye, sessiz ses kaydında 55'ten 66'ya, ayağa 20 saniyede bir sertçe çarpan biri varken 34'ten 77'ye, ayağın yeri değişince 59'dan 79'a çıktı. Değişmeyen kopyada iki sürüm neredeyse aynı sayıda ralli buldu (76 ve 77) ve sürüm 0.3 set aralarında beş fazla öneri verdi.
- **Sürüm 0.3'ün bilinen zayıflıkları:** Biri dakikada bir kameranın önünden geçerse bulucu çok ralli kaçırır (78 yerine 60) ve bunun için bir kod yazmaz. Şebeke ışığının bıraktığı kayan şeritleri gren sanır. Ayağın kısa kenarın yüzde 5,6'sından az kaymasını fark etmez. Kırpılmış ses ve yan sahanın sık düdüğü için de kod yazmaz.
- **Uygun olmayan video:** Sürüm 0.1 televizyon maçlarında görüntü ve sesle 141 rallinin 2'sini buldu ve yine `OK` durumuyla bitti. Sürüm 0.3 iki televizyon maçını da `CAMERA_MOVES` durumuyla reddeder. Geliştirici ret sınırlarını bu iki videoya da bakarak seçti, bu yüzden bu ret bir ölçüm sayılmaz.
- **Ses:** Uygulamanın kendi kamerası bugün ses kaydetmez (ADR-0108). O videolar için yalnız görüntü satırı geçerlidir.

G0–G8 kapıları `NOT_MEASURED` kalır. Sürüm 0.1'in temiz sayısı (0,869) G2 kapısının 0,90 hedefinin altındadır. Geliştirici bütün sürümleri tek bir maçta ölçtü. Bu yüzden `segment` varsayılan komut olarak kalır ve sunucu deneysel bulucuyu kullanmaz.

Etiketler, videonun adresi, bozulmuş kopyaların tablosu ve aynı sayıları veren komutlar `measurements/fixed_camera_1/README.md` dosyasındadır.

### Parametreler

Varsayılan bulucunun parametreleri mühendislik tahminidir ve hiçbiri bir maç videosundan gelmez. Yukarıdaki ayar denemesi bu değerleri değiştirmedi. Deneysel bulucunun 95 ayarını geliştirici sabit kameralı maçın 1. ve 2. setine ve o bölümün bozulmuş kopyalarına bakarak seçti (`volleystat_ml/fixed_camera/settings.py`). Ret sınırlarını seçerken iki televizyon maçına da baktı.

İki bulucu da `BASELINE` türünü taşır. `MODEL` türü ölçümü kayıtlı, eğitilmiş bir model ister.

### Hareket enerjisini yanıltan koşullar

Algoritma yalnızca görüntünün ne kadar değiştiğini ölçer ve hareketi kimin ya da neyin yaptığını bilmez. Aşağıdaki koşullar gerçek bir salonda bu yaklaşımı bozar. Bu liste algoritmanın çalışma biçiminden çıkar. İlk ölçüm hataları türüne göre saydı ve nedenlerini aramadı. Hangi koşulun baseline'ı hangi sıklıkta yanılttığını kimse ölçmedi.

| Koşul | Algoritmanın yapacağı hata |
|---|---|
| Oyuncular ralli aralarında hareket eder (rotasyon, kutlama, yer değiştirme, oyuncu değişikliği, mola). | Segmenter bu hareketi ralli olarak önerir ya da iki ralliyi tek aralıkta birleştirir. |
| Bir oyuncu sahadan çıkan topu toplar ya da top sahada yuvarlanır. | Segmenter rallinin bitişini geç koyar ya da top toplamayı ayrı bir ralli sayar. |
| Kamera titrer ya da sallanır. Kullanıcının elinde tuttuğu kamera karedeki bütün pikselleri değiştirir. | Enerji ralli dışında da yükselir. Segmenter sarsıntıyı ralli sayar ya da iki düzeyi ayıramaz ve hiç aralık döndürmez. Otomatik pozlama ve odak değişimi aynı etkiyi yapar. |
| Seyirciler, yedek oyuncular, hakem ya da yan sahadaki başka bir maç kadraja girer. | Segmenter bu hareketi sahadaki oyundan ayıramaz ve ralli olarak önerir. |
| Takımlar maçtan önce ısınır. | Segmenter ısınmayı ralli olarak önerir. Uzun bir ısınma eşiği de kaydırır, çünkü segmenter eşiği klibin bütününden çıkarır. |
| Ralli çok kısa sürer ya da takımlar çok hızlı servis atar. | Servis hatası gibi bir ralli 2000 ms sınırının altında kalabilir ve segmenter o ralliyi atar. İki ralli arasındaki boşluk 1500 ms'den kısaysa segmenter iki ralliyi birleştirir. |
| Kamera sahaya uzaktır ve oyuncular karede küçük kalır. | Hareket az piksel değiştirir. Enerji gürültü tabanına yaklaşır ve segmenter `NO_SEPARATION` döndürür. |
| Videoda hiç ralli yoktur ve zaman damgalarında uzun bir boşluk vardır ya da görüntü bir süre donar. | Segmenter boşluğu dinlenme, kalan gürültüyü oyun sayar ve boşluğun dışındaki bölümleri ralli olarak önerir. Enerji bu klibi, tamamen durağan bir görüntüde tek bir oyun bölümü taşıyan klipten ayıramaz. |

`docs/API_V1.md` sözleşmesine göre her öneri bir inceleme kartına gider ve kullanıcı karar vermeden istatistiğe girmez.

### Gerçek ölçüm için gereken adımlar

1. Ekip kullanım izni olan gerçek maç videolarını envantere (`01_VIDEO_ENVANTERI.csv`) yazar.
2. Anotatörler ralli sınırlarını `03_RALLI_GOLD.csv` ya da V3 JSON biçiminde etiketler. `validate-labels` komutu etiketleri denetler. İki anotatör aynı videoları birbirinden bağımsız etiketlerse `agreement` komutu iki etiket setinin uyumunu ölçer.
3. `make-splits` komutu test kümesini maç grubuna göre ayırır ve kilitler. Ekip komutun yazdığı `content_sha256` değerini dosyanın dışında bir yere, örneğin deney kaydına yazar. Envantere video eklenince ekip yeni kilidi `--previous` seçeneğiyle üretir ve iki kilidi `check-leakage` komutuyla karşılaştırır.
4. `segment` komutu test videolarını işler. `evaluate` komutu tahminleri gold etiketlerle karşılaştırır.
5. Bir kazanan bileşeni geldiğinde `evaluate-winner` komutu o bileşenin önerilerini gold kazananlarla karşılaştırır. Depoda bugün kazanan öneren bir bileşen yoktur.
6. Ekip bir maçın videosunu ve video zamanı taşıyan Data Volley dosyasını kullanma izni alırsa `check-scout` komutu o maçta elle etiket olmadan ralli ralli karşılaştırma yapar.

`evaluate` komutu 30'dan az gold rallide oran yazmaz. Komut bu durumda ham sayıları ve güven aralığını verir. Bu kural metin çıktısında da `--json` çıktısında da geçerlidir.

## Kurulum

Paket Python 3.10 ya da üstünü, `numpy` kütüphanesini ve `PATH` üzerinde `ffmpeg` ile `ffprobe` programlarını ister. Aşağıdaki komutlar depo kökünden çalışır:

```bash
sudo apt-get install -y ffmpeg
pip install -e ml
```

## Komutlar

Her komut `python -m volleystat_ml <alt komut>` biçiminde çalışır. Komutlar üç çıkış kodu kullanır: `0` başarıyı, `1` denetimin sorun bulduğunu, `2` komutun girdiyi kullanamadığını bildirir. Her alt komut `--help` seçeneğiyle kendi seçeneklerini listeler.

Komut kullanamadığı girdiyi standart hataya `error: ...` biçiminde tek satırla yazar ve hata izi (traceback) basmaz. Komutun okuyamadığı dosya, UTF-8 olmayan dosya, dosya yerine gelen klasör ve aralığının dışında kalan seçenek değeri bu gruba girer. Argüman ayrıştırıcı seçenek aralıklarını komut çalışmadan önce denetler. Bir dosyanın birden çok satırı kural bozuyorsa komut her satırı ayrı bir satırda yazar. Komutlar CSV ve JSON dosyalarını UTF-8 olarak okur ve başka kodlamayla gelen dosyayı tahminle çözmez. Yalnız `check-scout` komutu `.dvw` dosyasını her kod sayfasında okur, çünkü komutun kullandığı alanlar her kod sayfasında aynı baytlardır.

CSV okuyan her komut kapanmamış bir tırnağı, kapanan tırnaktan sonra gelen bir yazıyı ya da CSV sınırını aşan bir hücreyi bozuk kaydın başladığı satırın numarasıyla bildirir ve `2` koduyla çıkar. Başlık satırı da bu kurala girer. Kapanmamış bir tırnak sonraki bütün satırları tek bir hücreye çekerdi ve dosya o satırları sessizce kaybederdi. Bir hücrenin içinde tırnak isteyen kullanıcı tırnağı iki kez yazar ve hücreyi tırnak içine alır: `"""Final"" maci"`. Paketin 0.1 sürümü kapanmamış tırnağı ve kapanan tırnaktan sonra gelen yazıyı uyarı vermeden okuyordu. Sınırı aşan bir hücrede ise o sürüm hata iziyle ve `1` koduyla duruyordu. O sürümün kabul ettiği bir envanter ya da etiket dosyası bu yüzden şimdi bu satırda durabilir.

### segment

```bash
python -m volleystat_ml segment mac.mp4 --video-id V001 --out V001.pred.json
```

Komut tek bir video için ralli aralığı önerir ve sonucu JSON olarak yazar. Kullanıcı `--out` vermezse komut JSON'u standart çıktıya yazar. `--video-id` komutun çıktıya yazdığı kimliği belirler. Kullanıcı bu seçeneği vermezse komut dosya adının uzantısız hâlini kullanır. Komut ilerlemeyi `frames 96/200` biçiminde standart hataya yazar ve `--quiet` bu satırları kapatır.

Komut `--out` yolunu videoyu çözmeden önce denetler. `ffmpeg` videoyu sonuna kadar çözemezse komut sonuç yazmaz ve `2` koduyla çıkar.

Çıktı şu alanları taşır: `analyzer` (kimlik, sürüm, `BASELINE` türü), `mock: false`, `videoId`, `durationMs`, `status`, `frames` (işlenen ve beklenen kare), `energy`, `params` ve `rallies`. Her ralli `startMs`, `endMs`, `proposedWinner`, `confidence` ve `uncertaintyReasons` alanlarını taşır. Segmenter `startMs` ve `endMs` değerlerini videonun ilk karesinden milisaniye olarak sayar. `durationMs` kapsayıcının süresidir.

Parametrelerin hepsi `SegmenterParams` veri sınıfında durur ve komut satırından değişir. Argüman ayrıştırıcı her seçeneğin aralığını denetler. Komut `--exit-level` değerinden küçük bir `--enter-level` değerini de reddeder.

| Seçenek | Varsayılan | Görev |
|---|---|---|
| `--sample-fps` | 5.0 | Segmenter videodan saniyede bu kadar kare örnekler. Kaynak videonun kare hızını aşan bir değer kazanç sağlamaz, çünkü `ffmpeg` eksik kareyi tekrarlar ve segmenter kopya kareyi düzey kestiriminin dışında tutar. Ayrıştırıcı 240'tan büyük bir değeri reddeder. |
| `--frame-width`, `--frame-height` | 96, 54 | Segmenter enerjiyi bu boyuttaki gri karede hesaplar. Ayrıştırıcı 4096'dan büyük bir kenarı reddeder. |
| `--smooth-window-ms` | 1000 | Bu değer medyan filtresinin genişliğini belirler. Filtre tek karelik sıçramaları (sahne kesmesi, flaş) siler. Ayrıştırıcı bir günden (86.400.000 ms) uzun bir pencereyi reddeder. |
| `--noise-floor` | 0.05 | Segmenter bu değeri logaritmadan önce enerjiye ekler. Sıkıştırma gürültüsü böylece ayrı bir düzey oluşturmaz. |
| `--min-contrast-ratio` | 3.0 | Hareketli düzeyin durgun düzeye oranı bu değerin altında kalırsa segmenter aralık döndürmez. |
| `--enter-level` | 0.5 | Bir aralığın oluşması için en az bir örnek bu düzeye ulaşmalıdır. Değer, durgun düzey (0) ile hareketli düzey (1) arasındaki konumu gösterir. |
| `--exit-level` | 0.25 | Aralık, enerjinin bu düzeyin üstünde kaldığı komşu örneklerin hepsini kapsar. |
| `--merge-gap-ms` | 1500 | Segmenter aralarında bu süreden kısa boşluk kalan aralıkları birleştirir. |
| `--min-rally-ms` | 2000 | Segmenter birleştirmeden sonra bu süreden kısa aralıkları atar. |

### segment-fixed-camera

```bash
python -m volleystat_ml segment-fixed-camera mac.mp4 --video-id V001 --out V001.fixed.json
```

Bu komut bir deneydir. Komut arka çizginin arkasında sabit duran, oyuncuların üstünde boş yer gösteren ve kesme içermeyen bir video için yazıldı. Komut uygun olmadığını fark ettiği videoda öneri yazmaz ve nedeni `status` alanında söyler. Kullanıcı her öneriyi kendisi denetler.

Bulucu oyuncuların başının üstünde uçan topu, servisten önce duran ve servisle hareketlenen oyuncuları, hakemin düdüğünü ve vuruş seslerini arar. Bulucu bu işaretlerden en çok puan toplayan ralli dizisini seçer. İşaretleri aramadan önce kameranın küçük hareketini ve bütün karenin ışık değişimini görüntüden çıkarır. Kamera başka bir yere geçtiyse oyuncuların yerini her kamera yeri için ayrı arar. Topu o kaydın kendi grenine göre, düdüğü de çevresindeki beş dakikanın ses düzeyine göre ayırır. Sesin sustuğu yerde yalnız görüntüyü kullanır. Bulucu sahayı ve skoru tanımaz, kazanan önermez ve güven değeri üretmez.

| Seçenek | Varsayılan | Görev |
|---|---|---|
| `--inputs` | `auto` | Komut videodan neyi kullanacağını bu değerden okur. `auto` videoda ne varsa onu kullanır. `both` görüntü ve sesi, `picture` yalnız görüntüyü, `sound` yalnız sesi kullanır. İstenen girdi videoda yoksa komut `2` koduyla çıkar. |
| `--video-id`, `--out`, `--quiet` | | Bu seçenekler `segment` komutundaki gibi çalışır. |

Komut `segment` çıktısının biçimini yazar, bu yüzden `evaluate`, `check-result` ve `check-scout` komutları iki çıktıyı da okur. Çıktı `energy` alanını taşımaz ve şu alanları ekler: `experiment` (çıktının bir deneyden geldiğini söyleyen cümle), `inputs` (bulucunun kullandığı girdiler), `reasons` (sonucu zayıflatan durumların kodları) ve `evidence` (aşağıda).

`status` alanı şu değerlerden birini alır:

| `status` | Anlam |
|---|---|
| `OK` | Bulucu en az bir ralli önerdi. |
| `NO_RALLY` | Bulucu bütün videoya baktı ve öneri çıkaramadı. |
| `TOO_SHORT` | Video iki ralliye yetmeyecek kadar kısa. |
| `CAMERA_MOVES` | Kamera videonun dörtte birinden uzun bir sürede döner ya da yakınlaşır ya da yayın sahneyi keser. |
| `NO_ROOM_ABOVE_PLAYERS` | Oyuncuların üstünde kalan boş yer karenin dörtte birinden az. |
| `PICTURE_TOO_GRAINY` | Gren ya da şebeke ışığının kayan şeritleri topu örtecek kadar güçlü. |

Son üç durumda komut hiçbir ralli yazmaz. Yalnız görüntü o videolarda çok zayıf kalır: Boş pay yüzde 21 iken 88 rallinin 37'sini, gren 2,44 iken 23'ünü buldu. Görüntü ve ses aynı kopyalarda 74 ve 49 ralli buldu. Son iki sınır bu yüzden sesli bir videoda gereğinden sıkı olabilir.

`reasons` listesi uygulamanın cümleye çevirebileceği kodlar taşır ve sorun yoksa boş kalır:

| Kod | Anlam |
|---|---|
| `CAMERA_SWAYS` | Kamera kaydın büyük bölümünde sallanır. |
| `CAMERA_WAS_MOVED` | Kamera kayıt sırasında başka bir yere geçti, örneğin biri ayağın yerini değiştirdi. |
| `GRAINY_PICTURE` | Görüntü belirgin biçimde grenli ya da şeritlidir. |
| `FEW_PICTURES` | Video bulucunun istediğinden az kare taşır ya da kare hızı kayıt sırasında değişir. |
| `NO_SOUND` | Videoda ses yok ya da ses kaydı bütünüyle sessiz. Bulucu yalnız görüntüyü kullandı. |
| `PART_WITHOUT_SOUND` | Kaydın yüzde 5'inden uzun bir bölümünde ses yok. |
| `NO_WHISTLE` | Ses var, ama kaydın yarısından uzun bir bölümünde hakemin düdüğü duyulmuyor. |

`evidence` alanı kötü bir sonucun nedenini arayan kişiye yardım eder ve güven puanı olmaz:

| Alan | Anlam |
|---|---|
| `pictureGrain` | Hareketsiz bir pikselin kareden kareye olağan değişimi, gri düzey olarak |
| `cameraMovingShare` | Kameranın döndüğü, yakınlaştığı ya da sahnenin kesildiği sürenin payı |
| `cameraSway` | Görüntünün iki saniye içindeki olağan kayması, kısa kenarın payı olarak |
| `freeShare` | Karenin oyuncuların üstünde kalan boş payı |
| `flights` | Bulucunun izlediği uçuşların sayısı |
| `soundShare` | Kaydın kullanılabilir ses taşıyan payı |
| `whistles` | Tutulan yüksek seslerin sayısı. Bir bölümü insan sesidir. |

Bulucunun kullanmadığı girdiden gelen alanlar ve kısa bir videoda ölçemediği değerler `null` olur.

Aralıklar `segment` komutundaki gibi videonun ilk karesinden sayılır. Ses görüntüden önce başlıyorsa bulucu aradaki sesi atar. Dik tutulan ya da döndürme bilgisi taşıyan bir videoyu oynatıcının gösterdiği biçimde okur. Kimse bulucuyu gerçek bir dikey maç videosunda denemedi.

Ayarlar komut satırından değişmez. Bir ayar değişirse sürüm numarası da değişir, çünkü bu belgedeki sayılar 0.1 ve 0.3 sürümlerinin ayarlarına aittir.

### evaluate

```bash
python -m volleystat_ml evaluate --gold V001.gold.json --pred V001.pred.json
python -m volleystat_ml evaluate --gold 03_RALLI_GOLD.csv --pred tahminler.csv --tolerance-ms 1000 --seed 0 --json
```

Komut tahmin aralıklarını gold aralıklarla video video karşılaştırır ve sonuçları toplar. `--gold` seçeneği V3 etiket JSON'u ya da `video_id`, `start_ms` ve `end_ms` sütunlarını taşıyan bir CSV alır. `--pred` seçeneği `segment` çıktısını ya da aynı sütunları taşıyan bir CSV alır. İki seçenek de birden çok dosya kabul eder.

Komut şu kuralları uygular:

- Bir tahmin, başlangıcı ve bitişi ayrı ayrı toleransın içinde kalırsa bir gold ralliyle eşleşir. Varsayılan tolerans 1000 ms'dir.
- Eşleşme bire birdir. Komut en çok sayıda çift kuran eşlemeyi seçer. Komut, aynı sayıda çift kuran eşlemeler arasından toplam hatası en küçük olanı alır.
- Komut eşleşmeyen tahmini FP, eşleşmeyen gold ralliyi FN sayar.
- Komut TP, FP, FN, precision, recall ve F1 değerlerini yazar. Komut eşleşen çiftler için başlangıç ve bitiş hatasının medyanını ve 90. yüzdeliğini, ayrıca ortalama aralık IoU değerini yazar.
- Gold ralli sayısı 30'un altındaysa komut precision, recall ve F1 için oran yazmaz. Komut bu durumda ham sayıları (`18/20` gibi), örneklemin küçük olduğunu söyleyen bir uyarıyı ve güven aralığını yazar. `--json` çıktısı bu durumda `precision.value`, `recall.value` ve `f1` alanlarına `null` yazar, pay ve paydayı korur ve `percentagesReliable: false` alanını taşır. Komut aynı kuralı `videos` altındaki her videoya ayrı uygular.
- Komut precision ve recall için %95'lik bootstrap güven aralığı hesaplar. `--seed` rastgele sayı üretecinin tohumunu, `--resamples` yeniden örnekleme sayısını belirler. Aynı girdi ve aynı tohum aynı aralığı verir. Komut rallileri tek tek yeniden örnekler. Aynı maçın rallileri birbirine bağlıdır, bu yüzden yeni maçlar için geçerli aralık daha geniştir.
- Komut gold tarafındaki JSON dosyasını önce `validate-labels` kurallarıyla denetler ve hatalı etiketle ölçüm yapmaz.
- Komut gold tarafındaki CSV dosyasına aynı sıra, çakışma ve tekrar kurallarını uygular: Her videonun rallileri dosyada zaman sırasıyla durur ve çakışmaz. Komut kuralı bozan satırların numarasını yazar ve `2` koduyla çıkar. Tahmin dosyası bu kurallara bağlı değildir.
- Komut başlıktan fazla hücre taşıyan CSV satırını reddeder.
- Komut yalnız bir tarafta bulunan videoyu listeler ve sayıma katmaz.
- Argüman ayrıştırıcı `--tolerance-ms` (en az 0), `--resamples` (en az 1, en çok 1.000.000) ve `--seed` (en az 0) değerlerini denetler.

### evaluate-winner

```bash
python -m volleystat_ml evaluate-winner --gold 03_RALLI_GOLD.csv --pred V001.pred.json V002.pred.json
python -m volleystat_ml evaluate-winner --gold gold.csv --pred tahminler.csv --manifest TEST_LOCK_V1.csv --expect-sha256 <özet> --out hatalar.csv --json
```

Komut bir kazanan bileşeninin önerilerini gold kazananlarla karşılaştırır. Depoda bugün kazanan öneren bir bileşen yoktur ve `segment` her öneride `UNKNOWN` yazar. Komut yalnız ölçer: Komut model eğitmez ve kapı kararı vermez. Tanımlar devir paketinin `05_DENEY_METRIKLERI_KABUL_KAPILARI.md` belgesinden gelir. Kaynağın karar vermediği yerleri ADR-0116 kaydeder (`docs/ADR.md`).

Komut girdiyi şöyle okur:

- `--gold` seçeneği V3 etiket JSON'u ya da `03_RALLI_GOLD.csv` düzeninde bir CSV alır. Komut her rallinin kazananını (`winning_side`), gözlem durumunu (`observation_status`) ve etiket durumunu (`ground_truth_status`) okur. JSON dosyası etiket durumunu `groundTruthStatus` anahtarında taşır. Komut gold dosyasına `evaluate` komutunun sıra ve çakışma kurallarını uygular. Komut CSV dosyasında bu sütunlarda yalnız şemanın değerlerini kabul eder. `ground_truth_status` sütunu `SINGLE_HUMAN`, `DOUBLE_AGREED`, `ADJUDICATED`, `UNRESOLVABLE` ya da `NEEDS_MORE_EVIDENCE` değerini taşır ya da boş kalır.
- Komut iki isteğe bağlı sütunu da okur ve değerlerini denetler. `review_status` sütunu `UNREVIEWED`, `ACCEPTED`, `CORRECTED`, `UNRESOLVABLE` ya da `DISPUTED` değerini taşır. `winner_evidence` sütunu `VIDEO`, `SCOREBOARD`, `AUDIO`, `RULE_CONSTRAINT` ya da `EXTERNAL_NOTES` değerini taşır. İki sütun da boş kalabilir. Komut başka bir yazımı (`disputed` gibi) satır numarasıyla reddeder, çünkü yanlış yazılmış bir `DISPUTED` tartışmalı ralliyi puana katardı. JSON dosyası bu alanları `reviewStatus` ve `winnerEvidence` anahtarlarında taşır.
- Hiç ralli taşımayan bir gold dosyası etiketlenmiş bir videoyu göstermez. Komut o videoyu değerlendirmez ve "the gold file holds no rally" diye listeler. Bütün rallileri `NOT_ANNOTATED` olan ve hiçbir rallisi `UNRESOLVABLE` ya da `NEEDS_MORE_EVIDENCE` durumu taşımayan bir gold dosyası da hiçbir kazananı etiketlemez. Komut o videoyu da değerlendirmez ve "the gold file annotates no winner" diye listeler. Tahmin dosyası olan hiçbir videonun gold dosyası kazanan etiketlemiyorsa komut `2` koduyla çıkar. Komut kazananı `UNKNOWN` olan, etiketi `UNRESOLVABLE` ya da `NEEDS_MORE_EVIDENCE` olan videoyu ise değerlendirir, çünkü etiketçi o kayda baktı ve zor bir kayıt test kümesinde kalır.
- Komut gold ve tahmin CSV dosyalarını "Komutlar" bölümündeki katı kurala göre okur. Kapanmamış bir tırnak gold dosyasında sonraki rallileri sessizce kaybettirirdi.
- Komut değerlendirmediği videolardaki `HOME` ve `AWAY` önerilerini sayar ve yazar (`notEvaluated.automaticProposals`). Değerlendirilen videolar hiç karar taşımasa bile okur bu kararların var olduğunu görür.
- `--pred` seçeneği bir analizörün çıktısını alır: `segment` komutunun yazdığı biçimde JSON ya da `video_id`, `start_ms`, `end_ms` ve `proposed_winner` sütunlarını taşıyan CSV. `confidence` sütunu isteğe bağlıdır.
- Komut yalnız `proposedWinner` alanını okur. Komut kullanıcının kararını taşıyan `winner` alanını okumaz.
- Her öneri `HOME`, `AWAY` ya da `UNKNOWN` değerini taşır. Komut alanı taşımayan JSON rallisini ve boş CSV hücresini reddeder, çünkü yanlış yazılmış bir sütun adı bütün kararları çekimser gösterir.
- `confidence` 0 ile 1 arasında bir sayıdır ya da boştur. Komut ondalık virgülle yazılmış değeri (`0,85`) satır numarasıyla reddeder.
- Komut şu dosyaları reddeder: `"mock": true` taşıyan çıktı, türü `MOCK` olan analizörün çıktısı ve kullanıcının üzerinde çalıştığı ralli listesi (`rallyListVersion`, `listConfirmed`, `origin`, `status` ya da `winner` taşıyan belge). Komut aynı adları taşıyan CSV sütunlarını da reddeder. O listenin aralıkları kullanıcı düzeltmesi taşıyabilir ve kullanıcının işi model başarısına girmez.
- Bütün tahmin dosyaları aynı analizörü (`analyzer.id` ve `analyzer.version`) adlandırır ya da hiçbiri adlandırmaz. Komut karışımı reddeder.

Komut sayıları şu kurallarla çıkarır:

- Komut önerileri gold rallilerle `evaluate` komutunun eşlemesiyle eşler: Başlangıç ve bitiş ayrı ayrı `--tolerance-ms` değerinin içinde kalır ve eşleşme bire birdir. Varsayılan tolerans 1000 ms'dir.
- Kesin kazananı olmayan gold ralli hiçbir orana girmez. Komut o ralliyi şu nedenlerden ilk uyanıyla dışarıda tutar ve nedenleri sayar: `NOT_ANNOTATED`, `NEEDS_MORE_EVIDENCE`, `UNRESOLVABLE`, `REVIEW_DISPUTED`, `REVIEW_UNRESOLVABLE`, `WINNER_UNKNOWN`, `OBSERVATION_UNKNOWN`, `OBSERVATION_NOT_APPLICABLE`.
- Komut uygun rallileri iki katmana ayırır. `GOLD` katmanı etiket durumu `DOUBLE_AGREED` ya da `ADJUDICATED` olan rallileri tutar. `SINGLE` katmanı tek anotatörün etiketlediği ve durumu yazılmamış rallileri tutar. Komut her katmanın sayılarını ayrı verir.
- Komut `GOLD` katmanının başlığının altına çift etiketli kümenin zor rallilerini yazar: `UNRESOLVABLE` ve `NEEDS_MORE_EVIDENCE` sayısını ve bunlardan kaçının otomatik karar aldığını. Bu ralliler katmanın dışında kalır ve precision'ı kolay rallilere bırakır. Komut bu sayıları etiket durumundan okur ve kazananı boş kalmış bir `UNRESOLVABLE` etiketi de sayar. `--json` çıktısı aynı sayıları `hardCases` alanında taşır. `hardCases.statusGiven` etiket durumu yazan gold rallilerin sayısıdır. Hiçbir ralli durum yazmıyorsa komut zor vakaları sayamaz ve `--json` çıktısı bu sayılara `null` yazar. Rallilerin bir kısmı durum yazmıyorsa komut kaçının yazmadığını da söyler.
- Her uygun ralli tek bir sonuç alır: `CORRECT`, `WRONG`, `UNKNOWN` (bileşen çekimser kaldı) ya da `NOT_PROPOSED` (hiçbir öneri o ralliyle eşleşmedi).
- `selective_precision` doğru otomatik kararların otomatik kararlara oranıdır. `auto_coverage` otomatik kararların uygun rallilere oranıdır. Komut `UNKNOWN` oranını ve önerilmeyen rallilerin oranını da verir. Bu üç pay toplamda 1 eder. Komut dört oranın her birine bir güven aralığı yazar.
- Komut bir oranı yalnız o oranın paydası en az 30 ise yazar. Payda 30'un altındaysa metin çıktısı ham sayıyı (`18/20` gibi) ve güven aralığını yazar, `--json` çıktısı `value` alanına `null` yazar.
- Komut bir hedefin yanındaki payı hedefin öbür yanına yuvarlamaz. 189/199 payı hedefin altındadır ve komut onu `0.950` değil `0.9497` diye yazar. Aralığın ucu için de aynı kural geçerlidir.
- Güven aralığı %95'lik Wilson aralığıdır. Aralık rallileri birbirinden bağımsız sayar. Aynı maçın rallileri aynı salonu, kamerayı ve takımları paylaşır, bu yüzden yeni maçlar için geçerli aralık daha geniştir. Metin aralıkların dayandığı video sayısını yazar. `--manifest` verildiyse metin maç grubu sayısını da yazar. Bu sayılara yalnız uygun ralli taşıyan videolar girer. Hiçbir video uygun ralli taşımıyorsa hiçbir katman aralık yazmaz ve metin bu notu da yazmaz.
- Komut iki tür otomatik kararı sayar ve hiçbir orana katmaz: kesin kazananı olmayan bir gold ralliye verilen karar ve hiçbir gold ralliyle eşleşmeyen karar. Komut ikinci türü üçe ayırır: Öneri, başka bir önerinin eşleştiği gold rallinin ikinci önerisidir (`SECOND_PROPOSAL`), ya da öneri bir gold ralliyle çakışıyor ama sınırı toleransın dışında kalıyor (`OVERLAPS_GOLD`), ya da gold o aralıkta hiç ralli taşımıyor (`NO_GOLD_THERE`). Komut precision satırının altına bir alt sınır yazar: Komut eşleşmeyen her kararı yanlış saysaydı precision kaç olurdu.
- Komut önerileri dosyadaki sıralarına göre değil, içeriklerine göre eşler: Satırları karıştırılmış bir dosya aynı sayıları verir. Bir gold ralliyle eşleşen önerinin yanında aynı tarafı söyleyen, toleransın içinde kalan, o ralliye aynı uzaklıkta duran ve eşleşmeden kalan bir öneri varsa komut ikisinden güveni yüksek olanı o ralliye puanlar ve öbürünü `SECOND_PROPOSAL` diye sayar. Uzaklık başlangıç farkı ile bitiş farkının toplamıdır. Aralıkları farklı olsa da ya da öneriler birkaç ralliye uzansa da kural aynıdır. Güvenli bir yanlış karar bu durumda sayımdan kaçmaz. Eşleyici önce en çok çifti kurar. En büyük eşleşme güvenli öneriyi komşu bir rallide gerektiriyorsa komut güvenli öneriyi o ralliye, güveni düşük olanı bu ralliye puanlar. İki karar da puana girer.
- Bir öneri birden çok gold rallinin toleransına girerse aynı büyüklükte ve aynı toplam uzaklıkta birkaç eşleşme olabilir. Eşleyici o zaman birini seçer ve sayılar güven değerleriyle değişebilir. Kendi rallisine puanlanan öneriden daha uzak duran güvenli bir öneri o zaman `SECOND_PROPOSAL` olarak kalabilir ve "not scored, with a confidence of 0.90 or more" satırında görünür. Eşleyici aynı geometride önerileri toplam uzaklığı en küçük eşleşmeye göre yerleştirir. Bir sınırın bir milisaniye kayması o zaman başka bir kazanan söyleyen öneriyi komşu bir ralliye taşıyabilir ve o rallinin sonucunu değiştirebilir. Öneriler kendi en yakın rallilerinin adına konuştuğu için komut böyle bir dosyayı reddetmez. Komut bu yüzden böyle önerileri sayar ve bir uyarı satırı yazar (`proposalsReachingSeveralRallies`). Kesinleşmiş 1000 ms toleransta bunun için iki gold rallinin başlangıçları ve bitişleri birbirine en çok 2 saniye uzak olmalıdır.
- Komut her öneriyi toleransın içinde en yakın olduğu gold ralliye bağlar. Uzaklık başlangıç farkı ile bitiş farkının toplamıdır. En iyi eşleşmelerin birinde bir gold ralliyle eşleşen öneri de o rallinin adına konuşur. En iyi eşleşme en çok çifti ve bu çiftler arasında en küçük toplam uzaklığı verir. Bir öneri iki rallinin toleransına giriyorsa birden çok en iyi eşleşme olabilir. Komut bu kuralı yalnız aralıklardan okur, bu yüzden ret hiçbir güven değerine ve satır sırasına bağlı kalmaz. Bir gold rallinin adına konuşan öneriler farklı kazanan adlandırırsa (`HOME` ile `AWAY`, ya da bir taraf ile `UNKNOWN`) komut dosyayı reddeder ve `2` koduyla çıkar, çünkü bileşen o rallide tek bir karar vermedi. Komşu bir ralliye daha yakın olan ve o ralliyle eşleşen öneri hiçbir öneriyle çelişmez. Komut aynı tarafı iki kez söyleyen öneriyi reddetmez. İki `UNKNOWN` öneri hiçbir karar vermez ve komut onları da reddetmez.
- Komut her gold taraf için neyin önerildiğini sayar (`HOME`, `AWAY`, `UNKNOWN`, önerilmedi). Hep aynı tarafı söyleyen bir bileşen bu tabloda görünür.
- Değerlendirilen videoların önerileri arasında hiç `HOME` ya da `AWAY` yoksa komut oran ve aralık yazmaz ve hiçbir kazanan bileşeninin ölçülmediğini söyler. Böyle bir koşu kilitli test kümesinde de pilot koşudur. `segment` çıktısı bugün bu sonucu verir.
- Komut kazanan kanıtını (`winner_evidence`) yalnız bir kanıt yazan rallilerde sayar. Metin "evidence RULE_CONSTRAINT: 1 of the 5 that state an evidence" gibi bir satır yazar. Hiçbir ralli kanıt yazmıyorsa sayı `null` olur ve komut `0` yazmaz. Boş bir sütun da kanıt yazmaz.

Komut kalibrasyonu güven değeri taşıyan otomatik kararlardan hesaplar:

- Komut güven değerini önerilen tarafın doğru olma olasılığı olarak okur.
- Brier değeri güven ile sonuç arasındaki farkın karesinin ortalamasıdır. Komut Brier için tohumlu bir bootstrap aralığı verir (`--resamples`, `--seed`).
- Komut ECE'yi on eşit kutu üzerinden hesaplar. Kutu `[i/10, (i+1)/10)` aralığıdır ve 1,0 son kutuya girer. Komut ECE için aralık vermez. Kutulu ECE küçük örneklemde tam kalibre bir bileşen için de sıfırdan büyük çıkar. Komut bu yüzden bir referans yazar: Aynı güven değerlerini taşıyan tam kalibre bir bileşen bu örneklem boyunda ortalama kaç ECE gösterir ve 100 örneklemin 95'inde en çok kaç gösterir.
- Komut her dolu kutu için karar sayısını, ortalama güveni ve doğru karar sayısını yazar.
- Komut Brier ve ECE değerlerini yalnız güven taşıyan en az 30 karar varsa yazar. Kutu tablosu her zaman çıkar.
- Komut `--high-confidence` düzeyindeki (varsayılan 0,90) ve üstündeki kararları ve bunların yanlış olanlarını sayar. Hiçbir karar güven taşımıyorsa bu sayı `null` olur ve komut `0` yazmaz. Komut güven taşımayan yanlış kararları ayrıca sayar. Komut düzeyi verildiği gibi yazar ve 0,995 düzeyini metinde 0.99'a yuvarlamaz.

Komut her koşunun türünü ilk satırda söyler:

- Koşu şu koşulların hepsi tutarsa G3 kararının girdisidir (`GATE_INPUT`): `--manifest` bir kilit manifesti verir, `--expect-sha256` manifestin özetini kilit anında not edilen özetle karşılaştırır, videolar manifestin `test` kümesindedir, o kümenin her videosu için en az bir kazanan etiketleyen bir gold dosyası ve bir tahmin dosyası vardır, tolerans 1000 ms'dir, tahmin dosyaları analizörü adlandırır, değerlendirilen videolar en az bir `HOME` ya da `AWAY` önerisi taşır ve `GOLD` katmanı boş değildir.
- Başka her koşu pilot koşudur (`PILOT`). Komut tutmayan her koşulu yazar ve pilot koşuyu hiçbir hedefle karşılaştırmaz.
- Komut değişmiş bir manifesti, beklenen özetle tutmayan manifesti, manifestte olmayan videoyu, manifestte kümesi yazılmamış videoyu ve iki ayrı kümeden video karıştıran koşuyu reddeder.
- G3 bölümü dışarıda kalan gold rallileri nedenleriyle yazar. G3 bölümü puanlanmayan otomatik kararları da iki türüyle yazar: kesin kazananı olmayan ralliye verilen karar ve hiçbir gold ralliyle eşleşmeyen karar. G3 bölümü `GOLD` katmanının rallilerinin kaç videodan ve kaç maç grubundan geldiğini de yazar (`goldLayerVideos`, `goldLayerMatchGroups`).
- G3 hedefleri precision için en az 0,95 ve kapsama için en az 0,60'tır. Komut her hedefi `GOLD` katmanında ve kendi paydasında denetler. Payda 30'un altındaysa komut o hedefi denetlemez.
- Komut her hedef için nokta tahminini ve aralığı hedefle karşılaştırır ve dört durumdan birini yazar: Nokta tahmini ve aralığın tamamı hedefin üstünde, nokta tahmini üstünde ama aralık hedefin altına iniyor, nokta tahmini altında ama aralık hedefe ulaşıyor, aralığın tamamı hedefin altında.
- Denetlenen bir hedef tutmuyorsa komut nokta tahminlerinin hedefleri karşılamadığını yazar. Çekimser kalarak precision paydasını 30'un altına düşüren bir bileşen kapsama hedefini böylece gizleyemez.
- Komut `PASS` ya da `FAIL` yazmaz. Kapı kararını bir kişi verir ve imzalar. Karşılaştırma tamamlandıysa komut sonuç ne olursa olsun `0` koduyla çıkar.

Çıktılar:

- `--json` çıktısı aynı sayıları taşır. Her oran `value`, `numerator`, `denominator`, `reliable` ve `interval` alanlarıyla gelir. Çıktı okunan her dosyanın SHA-256 özetini, koşu türünü, nedenleri ve `g3` bölümünü de taşır.
- `--out` seçeneği hata analizi için bir CSV dosyası yazar. Dosya doğru karar dışındaki her sonuç için bir satır taşır: `WRONG`, `UNKNOWN`, `NOT_PROPOSED`, `AUTO_ON_INELIGIBLE_GOLD` ve `AUTO_UNPAIRED`. Sütunlar şunlardır: `video_id`, `kind`, `layer`, `gold_start_ms`, `gold_end_ms`, `pred_start_ms`, `pred_end_ms`, `gold_winner`, `proposed_winner`, `confidence`, `reason`. Komut var olan bir dosyanın üstüne yazmaz.
- Deney kaydı şablonuyla eşleme şöyledir: `TP` doğru otomatik karar sayısıdır, `FP` yanlış otomatik karar sayısıdır ve `predicted_n` otomatik karar sayısıdır. `FN` seçici bir karar için tanımlı değildir.

Bu sürüm şunları içermez: güven eşiği seçeneği ve risk-kapsama eğrisi (B6 deneyiyle gelir), video kalitesine, kameraya ve sete göre alt grup metrikleri ve arka uçtan analizörün dokunulmamış önerilerini veren bir dışa aktarma. Bir G3 kararı alt grup metriklerini de ister. Video başına sayılar `--json` çıktısının `videos` alanında durur.

Komut video kimliklerini adlarıyla karşılaştırır ve video dosyalarının özetini doğrulamaz. Kimse bu komutu gerçek bir kazanan bileşeninin çıktısıyla çalıştırmadı.

### agreement

```bash
python -m volleystat_ml agreement --a anotator_a.csv --b anotator_b.csv
python -m volleystat_ml agreement --a A_V001.json A_V002.json --b anotator_b.csv --tolerance-ms 1000 --out uyusmazliklar.csv --json
```

Komut iki anotatörün aynı videolara verdiği etiketleri karşılaştırır. Ekip B0 deneyini bu komutla ölçer (`docs/AI_PLAN.md`, bölüm 3 ve 4.3). `--a` seçeneği A anotatörünün dosyalarını, `--b` seçeneği B anotatörünün dosyalarını alır. Her dosya bir V3 etiket JSON'u ya da `03_RALLI_GOLD.csv` düzeninde bir CSV olabilir. CSV dosyası `video_id`, `start_ms` ve `end_ms` sütunlarını taşır. Komut `serving_side`, `winning_side` ve `observation_status` sütunlarını dosyada bulursa kullanır. İki seçenek de birden çok dosya kabul eder ve kullanıcı iki biçimi bir arada verebilir.

Komut şu kuralları uygular:

- Komut iki anotatörün dosyalarına `evaluate` komutunun gold kurallarını uygular. Komut kuralı bozan satırların numarasını yazar ve `2` koduyla çıkar.
- Komut ralli çiftlerini `evaluate` komutunun eşlemesiyle kurar. İki ralli, başlangıçları ve bitişleri ayrı ayrı `--tolerance-ms` değerinin içinde kalırsa bir çift oluşturur. Varsayılan tolerans 1000 ms'dir ve eşleşme bire birdir. Komut A'nın ralli sayısını, B'nin ralli sayısını, çift sayısını, yalnız A'da kalan ve yalnız B'de kalan ralli sayısını yazar.
- Komut çiftlerde başlangıç farkının ve bitiş farkının medyanını ve 90. yüzdeliğini, ayrıca ortalama aralık IoU değerini yazar.
- Komut kazanan tarafı (`winning_side`, JSON'da `winningSide`) ve servis tarafını (`serving_side`, JSON'da `servingSide`) yalnız iki anotatörün de doldurduğu çiftlerde karşılaştırır. Komut değerleri dosyadaki yazımıyla karşılaştırır ve `UNKNOWN` değerini de `HOME` gibi bir değer olarak ele alır. Komut CSV dosyasında `serving_side`, `winning_side` ve `observation_status` sütunlarında yalnız şemanın değerlerini ve boş hücreyi kabul eder. Komut başka bir yazımı (`home` gibi) satır numarasıyla bildirir ve `2` koduyla çıkar. Komut her alan için karşılaştırdığı çift sayısını, aynı değeri taşıyan çift sayısını, uyum oranını ve Cohen's kappa değerini yazar. Komut kappa değerini videoların toplamında bütün çiftler üzerinden yeniden hesaplar.
- Bir anotatör alanı boş bıraktıysa komut o çifti karşılaştırmaz ve ayrı bir sayıda gösterir (`notComparable`). İki anotatör de alanı boş bıraktıysa komut o çifti başka bir sayıda gösterir (`bothEmpty`). `observation_status` (JSON'da `observationStatus`) değeri `NOT_ANNOTATED` olan rallide komut kazanan alanını boş sayar. Şema `winningSide` alanını zorunlu tutar, bu yüzden anotatör kazananı etiketlemediğinde de bu alana bir değer yazar.
- İki anotatör de her çifte aynı tek değeri verdiyse beklenen uyum 1 olur ve kappa tanımsız kalır. Komut bu durumda kappa yerine nedeni yazar. Komut nedeni çift sayısı 30'un altındayken de yazar. `--json` çıktısı `kappa` alanına `null` yazar ve nedeni `kappaUndefinedReason` alanında taşır. Komut tanımsız kappa için 0 ya da 1 yazmaz.
- Karşılaştırılan çift sayısı 30'un altındaysa komut uyum oranını ve kappa değerini yazmaz. Metin çıktısı bu durumda ham sayıyı (`18/20 agree` gibi) ve örneklemin küçük olduğunu söyleyen bir uyarıyı yazar. `--json` çıktısı `agreementRate` ve `kappa` alanlarına `null` yazar ve `percentagesReliable: false` ile `minReliable: 30` alanlarını taşır. Komut aynı kuralı `videos` altındaki her videoya ayrı uygular.
- Komut birden çok videoyu karşılaştırdığında metin çıktısına her video için ralli sayılarını ve alan başına ham sayıları yazar. Komut video başına sınır farklarını ve oranları yalnız `--json` çıktısındaki `videos` alanına yazar.
- Komut yalnız bir anotatörün etiketlediği videoyu listeler ve hiçbir sayıma katmaz. İki anotatörün ortak videosu yoksa komut `2` koduyla çıkar.
- `--out` seçeneği hakem için bir CSV dosyası yazar. Dosyanın her satırı bir uyuşmazlığı gösterir ve şu sütunları taşır: `video_id`, `kind`, `a_start_ms`, `a_end_ms`, `b_start_ms`, `b_end_ms`, `a_value`, `b_value`. `kind` sütunu `ONLY_A`, `ONLY_B`, `WINNER` ya da `SERVING` değerini taşır. Toleransın dışında kalan bir sınır farkı bir `ONLY_A` ve bir `ONLY_B` satırı üretir. Bir anotatörün boş bıraktığı alan satır üretmez. Komut satırları video kimliğine ve zamana göre sıralar.
- Komut var olan bir dosyanın üstüne yazmaz. Komut olmayan bir klasörü de reddeder ve `2` koduyla çıkar.
- Karşılaştırma çalıştıysa komut uyum düzeyi ne olursa olsun `0` koduyla çıkar. Komut bir eşik uygulamaz ve uyumu "iyi" ya da "yeterli" diye nitelemez. Kararı ürün sahibi verir.
- Argüman ayrıştırıcı `--tolerance-ms` (en az 0) değerini denetler.

### check-result

```bash
python -m volleystat_ml check-result --result V001.official.json --pred V001.pred.json
python -m volleystat_ml check-result --result V001.official.json --pred V001.rallies.json --json
```

Komut bir maçın videosunda bulunan rallileri o maçın yayımlanmış resmi sonucuyla karşılaştırır. Bu karşılaştırma ralli etiketi istemez: Resmi set skoru her sette kaç sayı oynandığını söyler. Kaynak sayıların sırasını da yayımladıysa her sayıyı hangi takımın aldığı da bellidir. Geliştirici komutu gerçek bir maçta ilk kez 23 Aralık 2026'da çalıştırdı ve iki televizyon maçını denetledi. O koşu, resmi sayıya yakın bir adedin yanlış sınırları gizlediğini gösterdi ("Doğruluk durumu" bölümü).

Komutun bulduğu sonuçlar şunları kanıtlar:

| Sonuç | Anlam |
|---|---|
| Ralli resmi sayıdan az | En az aradaki fark kadar ralli kaçtı ya da başka bir ralliyle birleşti. Hakem rallisiz bir sayı verdiyse (ceza) fark bundan da doğabilir. Set satırında üçüncü bir neden daha vardır: Kişinin yazdığı aralık ya da rallinin sınırı kaymışsa komut o ralliyi setin dışında sayar. |
| Ralli resmi sayıdan çok | En az aradaki fark kadar ralli fazladır, bölünmüştür ya da tekrarlanmıştır. Tekrarlanan ralli kurala uygun bir rallidir ve sayı getirmez. Video altın set gibi resmi sonucun anlatmadığı bir oyun da gösterebilir. Set satırındaki fazla ralli, aralığı kayan başka bir sete de ait olabilir. |
| Ralli resmi sayıya eşit | Yalnız adet tutar. Kaçan bir ralli ile fazla bir ralli birbirini yine de götürebilir. |
| Ralli hiçbir sete düşmüyor | Resmi sonuç bu ralliyi anlatmaz. Bir setin başına ya da sonuna yakın duran ralli yine de o sete ait olabilir, çünkü yazılan aralık ya da rallinin sınırı kaymış olabilir. |

Komut maç toplamının anlamını yalnız toplam adetten çıkarır. Toplam tutuyor ve setler tutmuyorsa komut bunu maç satırında ayrıca söyler. Bir setin rallisi eksikse ve setlerin dışında ralli varsa komut o sete en yakın ralliyi ve aradaki süreyi yazar. Kullanıcı böylece set sonrası sevincin uzattığı bir ralliyi ya da erken yazılmış bir set sonunu bulabilir.

Komut rallinin doğru yerde başlayıp bittiğini hiçbir sonuçta kanıtlamaz. Bu ölçüm gold etiket ister ve `evaluate` komutu onu yapar. Komut hiçbir örneklem büyüklüğünde oran yazmaz ve yalnız ham sayıları (`18/20` gibi) verir.

`--result` seçeneği resmi sonuç dosyasını alır. Dosyayı bir kişi yazar:

```json
{
  "schemaVersion": "1",
  "videoId": "V001",
  "videoHoldsWholeMatch": true,
  "rules": {"setsToWin": 3, "setTarget": 25, "decidingSetTarget": 15},
  "source": {"url": "https://example.org/mac/1", "retrievedOn": "2026-12-20"},
  "sets": [
    {"home": 25, "away": 20, "points": null, "startMs": 312000, "endMs": 1710000},
    {"home": 32, "away": 30, "points": null, "startMs": 1902000, "endMs": 4050000},
    {"home": 25, "away": 23, "points": null, "startMs": 4241000, "endMs": 5830000}
  ]
}
```

- `source` alanı skorun okunduğu adresi ve günü taşır. Komut bu alan olmadan çalışmaz, çünkü kaynağı bilinmeyen bir skor hiçbir şey kanıtlamaz. Komut gelecekteki bir okuma gününü reddeder ve saat dilimi farkı için yalnız yarını kabul eder. Komut 1991'den önceki bir günü de reddeder, çünkü web 1991'de herkese açıldı.
- `home` ve `away` setin son skorudur. Dosyadaki `HOME` ile tahmin dosyasındaki `HOME` aynı takım olmalıdır. Komut takım adı okumaz ve bunu denetleyemez.
- `points` alanı setin sayılarını oynanış sırasıyla `H` ve `A` harfleriyle yazar. Kaynak sırayı yayımlamadıysa kullanıcı `null` yazar.
- `startMs` setin ilk servisinin, `endMs` son topunun videodaki zamanıdır. Kişi iki zamanı videoyu izlerken yazar. Kişi aralığı yalnız videonun baştan sona gösterdiği set için yazar, öbür sette iki alana da `null` yazar. İki zaman da milisaniyedir. Aralık sayı başına 1000 ms'den kısaysa komut dosyayı reddeder ve zamanların saniye olarak yazılıp yazılmadığını sorar.
- `videoHoldsWholeMatch` alanı videonun maçın bütün rallilerini gösterip göstermediğini söyler. Komut bunu dosyalardan anlayamaz, bu yüzden bir kişi beyan eder. Değer `false` ise komut yalnız aralığı olan setleri karşılaştırır. Hiçbir setin aralığı yoksa komut `2` koduyla çıkar.
- `rules` alanı ve içindeki her değer isteğe bağlıdır. Komut eksik değer yerine FIVB kuralını (3, 25, 15) kullanır.

Komut gerçek bir sonuç olamayacak dosyayı reddeder ve her hatayı ayrı bir satırda yazar: kurala göre bitmemiş bir set, maç kazanıldıktan sonra gelen bir set, kimsenin kazanmadığı bir maç, skoru tutmayan ya da set bittikten sonra süren bir sayı dizisi, çakışan ya da sırası bozuk set aralıkları, sayılarına göre çok kısa bir aralık, videonun süresini aşan bir aralık, 999'u aşan bir skor ve bilinmeyen bir alan. Şema `schemas/OFFICIAL_RESULT_V1.json` dosyasındadır. Bu şema bu depoya aittir ve devir paketinde yer almaz.

CEV kupalarının iki maçlı turlarında ikinci maçın ardından oynanabilen altın set maçın resmi skoruna girmez. Kullanıcı altın seti maçın sonuç dosyasına yazmaz. Her setin aralığı yazılıysa komut altın setin rallilerini setlerin dışında sayar ve set satırları bundan etkilenmez. Komut maç toplamına altın setin rallilerini de katar, bu yüzden maç satırı fazla ralli gösterebilir. Kullanıcı altın seti ikinci bir sonuç dosyasıyla karşılaştırabilir: `setsToWin` değerini 1, `setTarget` ve `decidingSetTarget` değerlerini 15 yazar, altın setin aralığını verir ve `videoHoldsWholeMatch` alanına `false` yazar. Komut o dosyayla yalnız bu aralığı karşılaştırır.

`--pred` seçeneği iki dosyadan birini alır:

- **`segment` çıktısı.** Komut `videoId` değerinin iki dosyada aynı olmasını ister.
- **Sunucunun ralli listesi.** Kullanıcı `GET /v1/analyses/{jobId}/rallies` yanıtının tamamını bir dosyaya kaydeder. Bu yanıt bugün `videoId` taşımaz. Komut bu yüzden listenin bu maça ait olup olmadığını denetleyemediğini yazar. Komut `REJECTED` durumundaki ralliyi saymaz. Kullanıcı kazananı seçtiyse komut onun kararını, seçmediyse analizörün `HOME` ya da `AWAY` önerisini kazanan sayar. Komut kaç kazananın kişiden, kaçının analizörden geldiğini ayrı yazar, çünkü kişinin doğru yanıtı analizör hakkında bir şey söylemez. Liste hangi rallinin taşındığını ya da birleştirildiğini göstermez. Bir kişi listede çalıştıysa komut sayımın listeyi anlattığını söyler. Listenin sürümü ilerlemiş ve listede kişinin başka bir izi kalmamışsa komut nedeni bilemediğini yazar: Kişi bir ralli taşımış ya da yalnız maç kuralını değiştirmiş olabilir. `--json` çıktısı bu bilgiyi `personWorkedOnList` alanında verir ve komut nedeni bilemiyorsa alan `null` olur. Komut boş listeyi reddeder ve 0 ralli saymaz, çünkü sunucu bitmemiş, düşmüş ya da iptal edilmiş analiz için boş liste döner.

Komut iki biçimde de mock analizörün çıktısını reddeder. Komut zamanı çakışan iki ralliyi de reddeder, çünkü iki kez yazılmış bir ralli kaçan bir rallinin yerini doldurur. Komut aynı alanı iki kez taşıyan JSON nesnesini iki girdide de reddeder, çünkü JSON okuyucusu yalnız son değeri tutar. Video kimliği, analizör adı, analizör sürümü ya da `status` alanı satır sonu gibi yazdırılamayan bir karakter taşıyorsa komut dosyayı yine reddeder.

Komut şu kuralları uygular:

- Maçın tamamını gösteren videoda komut toplamı her zaman karşılaştırır. Komut setleri yalnız her setin aralığı varsa tek tek karşılaştırır. Aralık yoksa komut farklı setlerdeki hataların birbirini götürebileceğini yazar.
- Bir ralli, orta noktasını içeren sete aittir. Komut hiçbir sete düşmeyen rallileri ayrı sayar ve maç toplamına katar.
- Komut takım başına kazanılan ralliyi yalnız sayılan her rallinin kazananı belliyse resmi skorla karşılaştırır.
- Komut sırayı yalnız sayı dizisi varsa, her rallinin kazananı belliyse ve ralli ile sayı adedi eşitse karşılaştırır. Maç toplamında her setin adedi de tutmalıdır. Komut uzunluğu farklı iki diziyi tahminle hizalamaz.
- Komut karşılaştırmadığı değerin nedenini yazar. `--json` çıktısı bu değere `null` yazar ve hiçbir zaman 0 yazmaz.
- Karşılaştırılan her değer tutuyorsa komut `0`, bir değer tutmuyorsa `1`, bir girdi kullanılamıyorsa `2` koduyla çıkar.

### check-scout

```bash
python -m volleystat_ml check-scout --scout mac.dvw --pred V001.pred.json
python -m volleystat_ml check-scout --scout mac.dvw --pred V001.rallies.json --offset-ms 4000 --out V001.rallies.csv
```

Profesyonel takımların istatistikçileri maçı Data Volley programıyla kodlar. Program kodları `.dvw` uzantılı bir dosyaya yazar. İstatistikçi dosyayı maçın videosuna bağladıysa dosya her servisin videonun kaçıncı saniyesinde atıldığını, her sayıyı kimin aldığını ve skoru taşır. Komut bu dosyayı bir videonun ralli listesiyle ralli ralli karşılaştırır. Bu karşılaştırmada kimse elle etiket yazmaz. Kullanıcı hem dosyayı hem o maçın videosunu kullanma iznine sahip olmalıdır. Komut bu izni denetleyemez.

Kimse bu komutla gerçek bir analizi bir maç dosyasıyla karşılaştırmadı. Geliştirici yalnız okuyucuyu açık lisanslı (MIT) iki örnek dosyada denedi. Okuyucu bu dosyalarda 213 ve 193 ralli buldu, bu sayılar set skorlarının toplamına eşittir. Aynı kaynaktaki dört dosya video zamanı taşımaz ve komut onları reddeder. Depo hiçbir `.dvw` dosyası içermez. Testler kendi dosyalarını uydurma bir maçtan üretir.

**Dosyanın söylediği ve söylemediği.** Video zamanları tam saniyedir. Servis satırı rallinin başlangıcını iyi gösterir. İstatistikçi sayı satırını top yere düştükten saniyeler sonra yazar, bu yüzden dosya rallinin bittiği anı hiçbir yerde taşımaz. Komut bitiş için hata vermez. Komut yalnız dosyanın kanıtladığı iki yanlışı sayar: son temastan önce biten tahmin ve sayı yazıldıktan sonra biten tahmin. İstatistikçi bir teması bir iki saniye geç yazabilir, bu yüzden komut 2 saniyeye kadar olan yanlışı yalnız sayar. Komut daha büyük bir yanlışı fark sayar. Bu kural olmasaydı her servise bir anlık tahmin koyan bir analiz de hiç bitmeyen ralliler bildiren bir analiz de tutuyor görünürdü.

Son temas satırının saniyesi yoksa ya da bu saniye kullanılamıyorsa dosya rallinin ne kadar sürdüğünü söylemez. Komut o rallide yalnız servisin saniyesini oynanmış sayar ve servisten sayı satırına kadar olan zamanı belirsiz bırakır. Sayı satırının da saniyesi yoksa bu zaman sonraki servise kadar sürer.

**Sayılar.** Komut şu sayıları set set ve dosyanın bütünü için verir:

| Ad | Anlam |
|---|---|
| found | Komut ralliyi bir tahminle eşledi. O tahmine dokunan her rallinin kendi tahmini, ralliye dokunan her tahminin kendi rallisi vardır. |
| missed | Ralliye hiçbir tahmin dokunmaz. |
| joined | Bir tahmin birden çok ralliye dokunur ve bu rallilerin en az birinin kendi tahmini yoktur. Komut hem tahminin eşi olan ralliyi hem eşsiz kalan ralliyi burada sayar. |
| split | Ralliye birden çok tahmin dokunur ve en az birinin kendi rallisi yoktur. |
| extra | Tahmin hiçbir ralliye dokunmaz. |
| unclear (tahmin) | Tahmin, dosyanın ne oynandığını söylemediği bir zamandadır. Komut bu tahmini yanlış saymaz. |
| unclear (ralli) | Rallinin uzunluğu belli değildir. Hiçbir tahmin ralliye dokunmaz, ama rallinin sürmüş olabileceği zamanda bir tahmin vardır. |

- Bir tahmin, servis ile son temas arasındaki zamanın en az 1 saniyesini kaplarsa ralliye dokunur. Tahmin servise en çok 2 saniye uzakta başlar ve servisten sonra biterse yine dokunur. Son temas ile sayı satırı arasındaki zaman sayılmaz, çünkü takımlar o sırada sevinir. Komut o zamanı saysaydı ralliler yerine sevinçleri bildiren bir analiz bütün rallileri bulmuş görünürdü.
- Komut ralliler ile tahminleri oyun sırasını bozmadan bire bir eşler ve ortak süresi en uzun olan eşlemeyi seçer. Komut hiçbir ralliyi ve hiçbir tahmini iki kez saymaz.
- Bir tahmin sonraki rallinin içine taşarsa ve o rallinin kendi tahmini varsa komut iki ralliyi de bulunmuş sayar. Sayı satırının saniyesi varsa komut bu taşmayı bitiş yanlışı sayar.
- Hem birleşmiş hem parçalanmış bir ralli yalnız joined altında durur. Komut parçaları yine sayar ve onların kaç ralliye ait olduğunu yazar.
- Komut belirsiz bir ralliyi kaçmış saymaz, ama o ralliyi doğru da saymaz. Hiçbir tahmin o servise 2 saniyeden yakın başlamadığı için başlangıç karşılaştırması tutmaz.
- Komut başlangıç hatasını yalnız bulunan rallilerde verir: medyan, 90. yüzdelik, 1 ve 2 saniye içinde kalan ralli sayısı. Dosya saniyeye yuvarlandığı için bu hatanın 1000 ms kadarı dosyadan gelebilir.
- Komut kazananı ve servis atan tarafı yalnız tahminin söylediği rallilerde karşılaştırır. Komut kişinin seçtiği kazananı analizörün önerisinden ayrı sayar. Servis tarafı isteğe bağlı `servingSide` alanından gelir. Bugün hiçbir bileşen bu alanı yazmaz.
- Komut hiçbir örneklem büyüklüğünde oran yazmaz. Komut karşılaştırmadığı değerin nedenini söyler ve `--json` çıktısında bu değere `null` yazar.

`HOME` dosyanın `*` ile, `AWAY` dosyanın `a` ile yazdığı takımdır. Tahmin dosyasındaki `HOME` aynı takım olmalıdır. Komut takım adı okumaz ve bunu denetleyemez.

**Kaymış zamanlar.** Kulüp videoyu başka bir kesimle yüklemiş olabilir. O durumda dosyanın bütün zamanları sabit bir süre kayar. Komut `--offset-ms` verilmedikçe zamanları olduğu gibi kullanır. Kullanıcı kaymayı şöyle ölçer: Kullanıcı maçın başından bir servisi videoda bulur ve videodaki zamandan dosyadaki zamanı çıkarır. Kullanıcı aynı işi maçın sonuna yakın bir serviste yineler ve iki fark tutuyorsa değeri komuta verir. Kaymasız koşunun yazdığı `--out` dosyası dosyadaki zamanı `start_ms` sütununda taşır. Komut kaymasız koşuyu reddediyorsa kullanıcı zamanı saniye olarak dosyanın servis satırında, 13. alanda bulur.

Yanlış bir kayma kötü bir analizi iyi gösterebilir, çünkü çok sayıda değer deneyen kişi tesadüfen uyan bir değer bulur. Komut buna karşı şu kuralları uygular:

- Komut hiçbir kaymayı kendiliğinden uygulamaz. Başlangıçlar sabit bir kaymayı gösteriyorsa komut değeri önerir ve sayıları o değerle de yazar.
- Komut bir değeri yalnız bütün servislerin en az yarısı ona uyuyorsa ve 10 saniyeden uzaktaki en iyi değer bunun en çok yarısı kadar servise uyuyorsa önerir. Ayrıca değer en az 10 servise ve kullanılan kaymanın uyduğu servislerin en az bir buçuk katına uymalı, kullanılan kaymadan da en az 2 saniye uzakta olmalıdır.
- Her ralliye geç başlayan bir analiz de kaymış bir dosya gibi görünür. Komut bu iki durumu ayıramaz ve önerisinin yanına bunu yazar. Yalnız videoyu izleyen kişi ayırabilir.
- Kullanıcı `--offset-ms` verdiyse komut kaymasız sayıları da yazar.
- Servislerinin yarısından azı öneriye uyan bir set varsa komut o seti söyler, çünkü video maçın içinde kesilmiş olabilir. Komut aynı denetimi kullanılan kayma için de yapar, yani uyarı kullanıcı öneriyi uyguladıktan sonra da çıkar. Komut bu denetimde 5 ralliden kısa seti atlar.
- `--json` çıktısı önerinin yanında onun uygulanmadığını (`applied`) ve metin çıktısındaki uyarıyı (`caution`) taşır.
- Kullanılan kaymayla bir ralli videonun dışına düşüyorsa komut `2` koduyla çıkar. Komut o ralliyi kaçmış saymaz. Komut videonun sonunu yalnız ralli listesi videonun süresini taşıyorsa denetler. Liste süreyi taşımıyorsa komut videonun sonundan sonraki rallileri kaçan rallilerden ayıramaz ve bunu yazar.

**Dosyanın denetimi.** Okuyucu dosyayı oyunun kurallarına göre denetler: Skor her sayıda bir artar, sayıyı alan takım sonraki servisi atar, setler mümkün bir skorla biter, zamanlar geri gitmez. Okuyucu setin 25 ya da 15 sayıya gittiğini varsaymaz, hedefi dosyadaki setlerden çıkarır. Okuyucu maçın bittiğini de varsaymaz.

Bir bozukluk bir ralliyi yanlış yere ya da iki kez koyabiliyorsa komut dosyayı reddeder ve `2` koduyla çıkar, çünkü o zaman kaçan bir ralli analizi değil dosyayı anlatır. Bu bozukluklar şunlardır: Data Volley bölümleri olmayan dosya, iki kez başlayan bölüm, yarıda kesilmiş satır, okunamayan set numarası ya da saniye, geri giden set numarası, zamanı ilerlemeyen servisler, bütün servisleri aynı saniyede olan dosya, ikinci bir video dosyası, hiç ralli taşımayan dosya, hiç video zamanı taşımayan dosya ve hiçbir servisinin yeri belli olmayan dosya.

Öbür bozukluklar uyarıdır, çünkü kalan ralliler yerinde durur. Komut her uyarıyı satır numarasıyla yazar. Düzeltilmiş skor, sayı satırı eksik bir ralli, serviste sırası tutmayan takım, servis satırı olmayan bir sayı (ceza da olabilir), yinelenen servis ve beklenmeyen bir set skoru bu gruba girer. Okuyucu şüpheli kazananı ve servis tarafını kullanmaz. Komut başlangıcı belli olmayan ralliyi karşılaştırmaz ve onu kaçmış saymaz.

Eksik bir satır iki ralliyi tek ralli gibi gösterebilir. Okuyucu bunu şöyle önler:

- Skor bir sayıyı atlıyorsa o sayının satırı eksiktir. Okuyucu ralliyi sayı satırından önceki son servisten başlatır. Okuyucu daha önceki servisi başka bir rallinin servisi sayar ve o zamanı belirsiz bırakır.
- Skor bir sayıyı atlıyorsa ya da şüpheliyse ve rallinin iki satırı arasında 10 saniyeden çok varsa satırlar iki ralliden gelmiş olabilir. Okuyucu o ralliyi yerleştirmez. Geliştirici iki örnek dosyada bir rallinin satırları arasında en çok 7, son temas ile sonraki servis arasında en az 16 saniye ölçtü.
- Bir rallide iki takım da servis atmış görünüyorsa okuyucu önceki sayıyı alan takımın servisini seçer. Okuyucu o takımı bilmiyorsa uzun bir aradan sonra gelen servisi seçer. İkisi de yoksa ya da ikisi çelişiyorsa okuyucu ralliyi yerleştirmez.
- Bir temas önceki satırdan 30 saniyeden çok sonra geliyorsa videonun saati sıçramıştır ya da satırlar eksiktir. Okuyucu o rallinin uzunluğunu belirsiz sayar.

Dosyayı bir insan yazar, bu yüzden kurala uyan bir satır da yanlış olabilir. Kullanıcı bir farkı analizörün hatası saymadan önce videoya bakar.

**Adlar.** Dosya oyuncu, antrenör, hakem ve salon adlarıyla doludur. Okuyucu yalnız sayıları ve tarafları tutar. Komut hiçbir çıktıda ve hiçbir hatada ad, dosyadan alınmış bir yazı ya da `.dvw` dosyasının yolunu göstermez, çünkü dosya adı çoğu zaman takım adlarını taşır. Kullanıcı boşluklu yolu tırnaksız yazarsa ya da `.dvw` dosyasını yanlış seçeneğe verirse komut nedeni söyler ve yolu yine göstermez. Komut `--json` çıktısında dosyayı yalnız SHA-256 değeriyle tanıtır. Depo herkese açıktır, bu yüzden `.gitignore` uzantısı büyük ya da küçük harfle yazılmış her `.dvw` dosyasını dışarıda tutar.

`--pred` seçeneği `check-result` komutunun okuduğu iki dosyadan birini alır ve komut o dosyaya aynı kuralları uygular. Dosya video kimliği taşımaz, bu yüzden komut iki girdinin aynı maça ait olup olmadığını denetleyemez. Hiçbir kayma öne çıkmıyorsa komut bunu yazar.

`--out` seçeneği her ralli için bir satır taşıyan bir CSV dosyası yazar. Kullanıcı bu dosyayla kaçan rallilere videoda atlar. Sütunlar şunlardır: `set`, `order` (setin kaçıncı sayısı), `start`, `start_ms`, `status`, `predicted_start_ms`, `predicted_end_ms`, `start_error_ms`, `winner`. Zamanlar videonundur, yani komut kaymayı eklemiştir. `status` sütunu `FOUND`, `MISSED`, `JOINED`, `SPLIT`, `UNCLEAR` ya da `NOT_COMPARED` değerini taşır. Komut var olan bir dosyanın üstüne yazmaz.

Karşılaştırılan her ralli bulunduysa, fazla tahmin yoksa, bulunan her ralli servise en çok 2 saniye uzakta başlıyorsa, dosya hiçbir bitişin 2 saniyeden çok yanlış olduğunu kanıtlamıyorsa ve karşılaştırılan her kazanan ve servis tarafı tutuyorsa komut `0` koduyla çıkar. Bunlardan biri tutmuyorsa komut `1`, bir girdi kullanılamıyorsa `2` koduyla çıkar. `0` kodu rallilerin doğru yerde bittiğini kanıtlamaz. Bu ölçümü `evaluate` komutu gold etiketlerle yapar.

### validate-labels

```bash
python -m volleystat_ml validate-labels V001.gold.json --duration-ms 5400000
```

Komut bir etiket dosyasını iki katmanda denetler. Birinci katman dosyanın yapısını `schemas/ANNOTATION_SCHEMA_V3.json` şemasına göre denetler. Bu katman şemayı kendi küçük yorumlayıcısıyla okur ve üçüncü taraf bir JSON Schema kütüphanesi kullanmaz. İkinci katman şemanın ifade edemediği kuralları uygular:

- Her rallide `0 <= startMs < endMs` koşulu geçerlidir. Kullanıcı `--duration-ms` verirse komut `endMs` değerinin video süresini aşmadığını da denetler. Komut bu durumda her aksiyonun `startMs` ve `endMs` değerlerini de video süresiyle karşılaştırır. Yalnız `startMs` taşıyan aksiyon da bu denetime girer.
- Ralliler dosyada zaman sırasıyla durur. Dosya `sequence` alanı taşıyorsa bu alan kesin artar. Dosya `setNumber` alanı da taşıyorsa komut sırayı her set için ayrı izler.
- Ralliler çakışmaz. Bir rallinin bitişi sonraki rallinin başlangıcına eşit olabilir.
- `winningSide`, `servingSide` ya da `observationStatus` alanı `UNKNOWN` olan ralli bir `uncertaintyReason` taşır.
- Bir rallide en çok bir aksiyon `endEvent: true` değerini taşır.
- Dosya `groundTruthStatus` alanı taşıyorsa her ralli bu alanı taşır ve alan `SINGLE_HUMAN`, `DOUBLE_AGREED`, `ADJUDICATED`, `UNRESOLVABLE` ya da `NEEDS_MORE_EVIDENCE` değerini alır. Komut CSV yazımını (`ground_truth_status`) JSON dosyasında reddeder, çünkü `evaluate-winner` komutu o adla yazılmış durumu görmez.
- Bir ralli `winnerEvidence` alanı taşıyorsa alan `VIDEO`, `SCOREBOARD`, `AUDIO`, `RULE_CONSTRAINT` ya da `EXTERNAL_NOTES` değerini alır ya da `null` kalır. Komut CSV yazımını (`winner_evidence`) JSON dosyasında aynı nedenle reddeder.

Komut her sorunu konumuyla birlikte ayrı bir satıra yazar. Şu satır bir örnektir: `$.rallies[2]: endMs (36000) is after the end of the video (35000 ms)`. Komut sorun bulursa `1` koduyla çıkar. Komut dosyayı okuyamazsa ya da dosya geçerli JSON değilse `2` koduyla çıkar, çünkü bu durumda hiçbir denetim çalışmadı.

`sequence`, `setNumber`, `endEvent` ve `groundTruthStatus` alanları şemada yoktur. `sequence`, `setNumber` ve `groundTruthStatus` alanları `03_RALLI_GOLD.csv` şablonundaki `sequence`, `set_number` ve `ground_truth_status` sütunlarının JSON yazımıdır. `endEvent` alanı devir paketindeki `04_AKSIYON_GOLD.csv` şablonunun `end_event` sütununa karşılık gelir.

### make-splits

```bash
python -m volleystat_ml make-splits --inventory 01_VIDEO_ENVANTERI.csv --out TEST_LOCK_V1.csv --seed 0
python -m volleystat_ml make-splits --inventory 01_VIDEO_ENVANTERI.csv --previous TEST_LOCK_V1.csv --out TEST_LOCK_V2.csv --seed 0
```

Komut bir video envanterini okur, videoları kümelere dağıtır ve kilit manifestini yazar:

- Komut videoları `match_group_id` değerine göre gruplar ve her grubu bütün olarak tek bir kümeye koyar. Aynı maçın kareleri böylece iki kümeye dağılmaz.
- Varsayılan paylar train için 0,70, validation için 0,15 ve test için 0,15 değeridir. `--ratios 0.70,0.15,0.15` seçeneği payları değiştirir. Argüman ayrıştırıcı negatif payı ve toplamı 1 etmeyen payları reddeder.
- Komut envanterin `split` sütununda kayıtlı kümeyi korur.
- `--previous` seçeneği önceki kilit manifestini verir. Komut o manifestteki her atamayı değiştirmeden korur ve yalnız manifestin tanımadığı videoları ve maç gruplarını dağıtır. Kilitli bir maç grubuna eklenen yeni video o grubun kümesine girer. Komut bu seçenek olmadan payları baştan hesaplar. Envantere eklenen tek bir maç o zaman kilitli bir test maçını train kümesine taşıyabilir.
- Komut özeti tutmayan, özet satırı taşımayan ya da başlıktan fazla hücreli satır içeren önceki manifesti reddeder. Komut önceki kilit ile envanterin `split` sütunu çelişirse de hata verir.
- Komut önceki kilitte bulunan ve envanterden çıkan videoların kimliklerini yazar. Yeni kilit bu videoları içermez.
- `training_allowed` değeri `true` olmayan bir video train kümesine girmez. Komut o videonun bütün maç grubunu validation ya da test kümesine koyar. Envanter böyle bir videoyu train kümesinde gösteriyorsa komut hata verir ve manifest yazmaz.
- Komut boş `match_group_id` değerini, 64 onaltılık hane taşımayan `sha256` değerini, iki kez geçen `video_id` değerini ve iki ayrı maç grubunda görünen aynı `sha256` değerini reddeder.
- Komut manifesti `11_TEST_MANIFEST.csv` sütunlarıyla yazar. Manifestin son satırı (`# content_sha256=...`) başlığın ve satırların SHA-256 özetini taşır. Komut aynı özeti ekrana da yazar. Ekip bu değeri dosyanın dışında saklar.
- Komut var olan bir dosyanın üstüne yazmaz. Değişen bir test kümesi yeni bir adla yeni bir sürüm olur.
- Aynı envanter ve aynı `--seed` aynı dağılımı verir.

### check-leakage

```bash
python -m volleystat_ml check-leakage TEST_LOCK_V1.csv --expect-sha256 <kilit anındaki özet>
python -m volleystat_ml check-leakage TEST_LOCK_V1.csv TEST_LOCK_V2.csv
python -m volleystat_ml check-leakage 01_VIDEO_ENVANTERI.csv
```

Komut bir ya da birden çok dosya okur. Her dosya bir kilit manifesti ya da bir envanterdir. Komut her dosyada iki kümede birden görünen her `match_group_id` ve her `sha256` değerini yazar. Envanter okurken komut train kümesinde duran ve `training_allowed` değeri `true` olmayan videoları da yazar.

Manifest okurken komut özeti yeniden hesaplar, her çalışmada `content_sha256` değerini yazar ve dosya kilitten sonra değiştiyse bunu bildirir. Komut başlıktan fazla hücre taşıyan manifest satırını da sorun sayar, çünkü özet yalnız manifest sütunlarını kapsar. Biri manifesti düzenleyip özet satırını da yeniden hesaplarsa dosya kendi içinde tutarlı kalır. Bu değişikliği yalnız ekibin kilit anında dosyanın dışına yazdığı özet ortaya çıkarır: `--expect-sha256` seçeneği o özeti alır ve dosya başka bir özet verirse komut `1` koduyla çıkar. Kullanıcı birden çok dosya verirse seçeneği her dosya için bir kez ve dosyalarla aynı sırada yazar.

Komut birden çok dosya alınca dosyaları birbiriyle de karşılaştırır. Komut bir dosyada bir kümede, başka bir dosyada başka bir kümede duran her `video_id` ve her `match_group_id` değerini yazar. Bu denetim eski kilitte test kümesinde duran bir maçın yeni kilitte train kümesine geçtiğini gösterir.

Komut sorun bulursa `1` koduyla çıkar.

## Arka uç adaptörü

`backend/app/analyzers/motion_baseline.py` dosyasındaki `MotionBaselineAnalyzer` sınıfı segmenter'ı arka ucun `Analyzer` arayüzüne bağlar:

- Analizörün kimliği `motion-baseline`, türü `BASELINE` değeridir. Sürüm `segmenter.ALGORITHM_VERSION` sabitinden gelir.
- Adaptör her öneride `proposed_winner` alanına `UNKNOWN`, `confidence` alanına `None` ve belirsizlik nedenine `NO_WINNER_MODEL` yazar.
- Adaptör ilerlemeyi `DETECTING_RALLIES` aşamasında `FRAMES` birimiyle bildirir.
- Adaptör çözemediği videoyu `VIDEO_UNREADABLE`, diğer segmenter hatalarını `ANALYZER_ERROR` koduyla bildirir. `ffmpeg` programının sonuna kadar çözemediği video da `VIDEO_UNREADABLE` koduyla başarısız olur ve adaptör segmenter'ın okuyabildiği bölüm için öneri döndürmez.
- Segmenter öneri zamanlarını videonun ilk karesinden sayar. Adaptör her öneriyi `[0, durationMs]` aralığına kırpar ve bu aralığın tamamen dışında kalan öneriyi atar.
- Segmenter aralık bulamazsa adaptör boş liste döndürür. Sözleşmeye göre iş bu durumda `NO_RALLIES_FOUND` koduyla başarısız olur.
- `volleystat_ml` paketi kurulu değilse adaptör kurulum komutunu söyleyen bir `ImportError` fırlatır. `app.analyzers.load_analyzer` işlevi bu hatayı `AnalyzerNotAvailable` hatasına çevirir.

`docs/API_V1.md` belgesinin 2. bölümüne göre sunucu bu adaptörü `VOLLEYSTAT_ANALYZER=motion-baseline` değeriyle seçer.

## Testler

```bash
cd ml
pip install -e ".[test]"
python -m pytest -q
```

Testler bir oturum fixture'ında `ffmpeg` ile sentetik klipler üretir. Klipler 320x180 boyutunu aşmaz. Varsayılan bulucunun klipleri en çok 45 saniye, deneysel bulucunun çizilmiş salonu en çok 78 saniye sürer. `ffmpeg` kurulu değilse pytest klip isteyen testleri atlar. `VOLLEYSTAT_REQUIRE_FFMPEG=1` değişkeni bu atlamayı hataya çevirir.

Adaptörün testi de bu klasörde durur (`tests/test_backend_adapter.py`), çünkü arka uç testleri `volleystat_ml` paketini kurmaz. `tests/test_official.py` set ve maç kuralını sunucunun kuralıyla (`backend/app/report.py`) karşılaştırır. `tests/test_measurements.py` iki ölçümün etiket dosyalarını ve skorlarını denetler. Bu test video istemez. `tests/court_clips.py` deneysel bulucunun çizilmiş salonunu üretir. `tests/scout_files.py` uydurma maçlardan `.dvw` dosyaları üretir ve hiçbir satırını gerçek bir dosyadan almaz.

GitHub Actions bu testleri `.github/workflows/ml-tests.yml` iş akışıyla çalıştırır. İş akışı `ml/` klasörüne, adaptör dosyasına, adaptörün dayandığı arayüz dosyalarına ya da `backend/app/report.py` dosyasına dokunan her PR'da başlar. Aynı dosyalara dokunan ve `main` dalına gelen her push da iş akışını başlatır.
