# Sabit kameralı bir maçta ilk ölçüm

Bu klasör, arka çizginin arkasında sabit duran bir kamerayla çekilmiş bir maçın ralli etiketlerini ve set skorlarını tutar. Geliştirici bu maçta iki ralli bulucuyu ölçtü. Birincisi paketin varsayılan bulucusudur (`motion-baseline` 0.2, `segment` komutu). İkincisi bu kamera türü için yazdığı deneysel bulucudur (`ball-in-the-air`, `segment-fixed-camera` komutu). Geliştirici deneysel bulucunun 0.1 sürümünü 23 ve 24 Aralık 2026'da, 0.2 sürümünü 28 Aralık 2026'da, 0.3 sürümünü 29 Aralık 2026'da ölçtü. Paket bugün sürüm 0.3'ü taşır.

Varsayılan bulucu bu maçta hiçbir ralli önermedi. Deneysel bulucunun 0.1 sürümü görüntü ve sesle iki kapalı setteki 87 rallinin 76'sını buldu ve 88 öneri verdi. Geliştirici o sürümün ayarlarını seçerken iki kapalı seti kullanmadı. Bu klasördeki tek temiz sonuç budur.

Sürüm 0.1 aynı maçın bozulmuş kopyalarında çok ralli kaçırdı ve bunu kullanıcıya bildirmedi. Geliştirici sürüm 0.2'yi bu yüzden yazdı. İki inceleme o sürümde yeni kusurlar buldu: Kameranın önünden geçen bir kişi ya da yeri değişen bir ayak sürüm 0.2'yi bozuyordu. Geliştirici bu kusurlar için sürüm 0.3'ü yazdı. Sürüm 0.3 aynı iki setin değişmeyen kopyasında 77, sallanan kopyasında 79, ayağın yeri değişen kopyasında 79 ralli buldu. Sürüm 0.1 bu kopyalarda 76, 43 ve 59 ralli bulmuştu. Sürüm 0.2'nin ve 0.3'ün temiz sayısı yoktur, çünkü geliştirici onları yazmadan önce sürüm 0.1'in o setlerdeki yanlışlarını okudu.

Buradaki her sayının beş sınırı vardır:

- Sayılar tek bir maçtan gelir. Salon, kamera, hakem ve takımlar dört sette de aynıdır. Sayılar başka bir salondaki maç hakkında bilgi vermez.
- Kamera yüksekte ve uzakta durur ve neredeyse hiç kıpırdamaz. Oyuncuların üstünde karenin yarısından çoğu boş kalır. Alçak bir ayaktaki telefon başka bir görüntü verir ve kimse bulucuyu öyle bir videoda ölçmedi.
- Etiketleri, ikinci okumayı ve sonucun denetimini yapay zekâ yaptı. Hiçbir insan bu etiketleri doğrulamadı.
- 3. ve 4. set yalnız bir kez, sürüm 0.1 için temiz test oldu. O testten sonra seçilen ya da değişen hiçbir şeyin temiz sayısı yoktur ve sürüm 0.2 ile sürüm 0.3 bütünüyle o testten sonra oluştu. Yeni bir temiz sayı ikinci bir maç ister.
- G0–G8 kapıları `NOT_MEASURED` kalır, çünkü plan kilitli bir test kümesi, iki anotatör ve birden çok maç ister (`docs/AI_PLAN.md`).

## Dosyalar

| Dosya | İçerik |
|---|---|
| `FIXED1.labels.json` | Videodaki 175 ralli: 1. sette 44, 2. sette 44, 3. sette 40, 4. sette 47 |
| `FIXED1_set1.official.json` … `FIXED1_set4.official.json` | Dört setin skoru, `check-result` komutunun okuduğu biçimde |

`HOME` sarı formalı takımdır. `AWAY` açık mavi ve beyaz formalı takımdır.

## Video

Depo videoyu içermez. Aşağıdaki adres ve özet dosyayı tanıtır.

| Kimlik | archive.org öğesi | Dosya | Süre | md5 |
|---|---|---|---|---|
| `FIXED1` | [PartidoContraLicorsArta1](https://archive.org/details/PartidoContraLicorsArta1) | `Partido contra licors Arta(1).MP4`, 2.050.794.182 bayt, 1280x720, saniyede 25 kare, sesli | 6876 sn | `51502969705837cc017547a7bdb15a71` |

Yükleyici öğeye kamu malı işareti (Public Domain Mark) koydu. Bu işaret yükleyicinin kendi beyanıdır ve kimse beyanın doğruluğunu denetlemedi. Kimse videoyu yükleyicinin çekip çekmediğini, görüntüdeki kişilerin yaşını ve iznini de bilmiyor. Depo bu yüzden yalnız adresi ve özeti taşır.

## Etiketler nasıl oluştu

Yapay zekâ videonun karelerini ve duvardaki skor tabelasını okudu, düdüğü seste aradı ve her ralli için dört değer yazdı: başlangıç, bitiş, servis atan taraf ve kazanan taraf. Başlangıç servis temasıdır. Top yere ya da duvara değince, dışarı çıkınca ya da hakem düdük çalınca ralli biter. Oyuncu topu tutarsa ralli düdükle biter. 3. ve 4. setin rallilerini ararken okuma bir top izleme modelinden de yararlandı ve sınırları yine karelerden ve sesten yazdı. İki bulucu da o modeli kullanmaz.

İkinci bir yapay zekâ okuması 48 ralliyi (her setten 12) ilk etiketleri görmeden yeniden etiketledi. İki okuma 48 rallinin hepsinde aynı kazananı, aynı servis tarafını ve servisin atıldığı aynı arka çizgiyi yazdı. İki okumanın farkının medyanı başlangıçta 20 ms, bitişte 40 ms çıktı. Yalnız bir bitişte fark 500 ms'yi aştı. Okuma bu karşılaştırmadan sonra sekiz sınırı düzeltti ve o rallilerin `notes` alanına "corrected" sözcüğüyle eski değeri yazdı. Bu uyum iki insanın uyumunu göstermez, çünkü iki okuma da aynı yanlışa düşebilir. Klasör ikinci okumanın dosyasını içermez.

Bu depo bu etiketlere **referans etiket** der ve "gold" sözcüğünü insanların doğruladığı etikete saklar. Her ralli `reviewStatus: "UNREVIEWED"` değerini taşır.

`sequence` alanı rallinin setteki sırasını verir. Takımlar 1. setin 14. rallisini tekrar oynadı ve o ralli sayı getirmedi. O ralli bu yüzden `winningSide: "UNKNOWN"` taşır ve 1. sette 43 sayıya karşı 44 ralli vardır.

`winnerEvidence` alanı kazananın kanıtını söyler:

| Değer | Ralli | Anlam |
|---|---|---|
| `SCOREBOARD` | 155 | Okuma kazananı duvardaki skor tabelasından yazdı. Tekrar oynanan ralli de bu sayıdadır: O rallide tabela değişmedi. |
| `VIDEO` | 17 | Okuma kazananı topun düştüğü yerden yazdı. Bu rallilerin hepsi 4. settedir. |
| `RULE_CONSTRAINT` | 3 | Tabela sayıyı geç ya da yanlış gösterdi. Okuma kazananı sonraki servisi atan taraftan ya da düzelen skordan çıkardı (`S1-P30`, `S2-P29`, `S4-P44`). |

### Belirsiz sınırlar

175 başlangıcın hepsi `SURE` durumundadır. 96 bitiş de `SURE` taşır. Kalan 79 bitişte bir oyuncu, file ya da kadraj topun yere değdiği anı gizler. Dosya bu bitişlere `ESTIMATE` ve bir `endIntervalMs` aralığı yazar. Aralıkların medyan genişliği 0,5 saniye, en genişi 2,4 saniyedir. En az sekiz `SURE` bitişte de bir oyuncu teması kısmen gizler (`S1-P08`, `S1-P18`, `S4-P02`, `S4-P12`, `S4-P23`, `S4-P31`, `S4-P36`, `S4-P37`). Okuma o bitişi topun yolundan ya da sesten çıkardı ve etiketin notuna bunu yazdı. Tahmin sayısı setlere göre sırayla 22, 31, 16 ve 10'dur. `measurements/tv_2009_2010/README.md` bu alanların anlamını tablo olarak verir.

## Set skorları

Skorlar salonun duvarındaki tabeladan gelir ve yapay zekâ onları videodan okudu: 25-18, 19-25, 25-15, 22-25. Kimse bu skorları yayımlanmış bir sonuçla karşılaştırmadı. Her setteki ralli ve kazanan sayısı bu skora eşittir (1. setteki tekrar dışında). Okuma kazananların çoğunu aynı tabeladan yazdı, bu yüzden bu eşitlik etiketin bağımsız bir kanıtı olmaz.

Dosya setler 2-2 iken, beşinci setten önce biter. Depo bu yüzden maçın sonucunu yazmaz. `check-result` komutu kimsenin kazanmadığı bir maçı reddeder. Bu klasör her sete kendi dosyasını verir ve o dosyada seti tek setlik bir maç olarak anlatır (`setsToWin: 1`). Komut bu dört dosyada seti "set 1" diye yazar.

## Geliştirme setleri ve kapalı setler

Geliştirici sürüm 0.1'in kurallarını ve ayarlarını yalnız 1. ve 2. setle (88 ralli) seçti. 3. ve 4. set (87 ralli) kapalı kaldı. Geliştirici kodu ve ayarları 23 Aralık'ta dondurdu, kapalı setlerin etiket dosyalarını ancak o andan sonra açtı ve dondurulmuş sürümü onlarla bir kez karşılaştırdı. Geliştirici dondurmadan önce kapalı setlerin ralli sayısını ve üç rallinin bitiş anını biliyordu.

Geliştirici sürüm 0.2'yi de yalnız ilk iki setle ve o bölümün bozulmuş kopyalarıyla kurdu:

- **Kural ayarları:** Geliştirici yedi ayar için ikişer değer denedi (128 birleşim). İlk 3290 saniyeyi sekiz zaman dilimine böldü ve her dilimi öbür yedi dilimin seçtiği birleşimle puanladı. Ayrılan dilimlerin ortalama puanı 0,802'den 0,830'a çıktı ve beş ayar değişti. Denenen değerler aynı iki setin daha önceki bir taramasından gelir, bu yüzden kazanç olduğundan biraz büyük görünebilir. Puan 0,7, 1 ve 1,5 saniyelik toleranslardaki F1 değerlerinin ortalamasıdır.
- **Görüntü eşikleri:** Geliştirici 48 birleşimi değişmeyen, sallanan ve grenli kopyalarda karşılaştırdı. Yakın birleşimlerin puanı bir iki ralli kadar oynadı. Geliştirici bu yüzden kopyaların hepsinde dengeli duran bir birleşim seçti.
- **Dondurma:** Geliştirici kodu ve ayarları 28 Aralık 2026'da dondurdu (commit `77c7c00`) ve 3. ve 4. seti ancak sonra çalıştırdı. O sonuçlara bakarak sürüm 0.2'de hiçbir şeyi değiştirmedi.

Sürüm 0.3 yukarıdaki ayarları korur ve şu kuralları değiştirir:

- **Kameranın önündeki kişi:** Biri karenin olağandan çok daha büyük bir bölümünü kaplarsa bulucu o kareleri oyuncuların yerini ararken saymaz.
- **Sert çarpma:** Bulucu birbirine hiç uymayan iki kare arasında top aramaz.
- **Yeri değişen ayak:** Bulucu her dakika için bir salon görünümü saklar. Kamera başka bir yere geçince bulucu oyuncuların yerini her kamera yeri için ayrı arar.
- **Gren:** Bulucu yalnız grenden doğan uyumsuzluğu kesme saymaz.
- **Kare hızı:** Her n'inci kareyi almak saniyede 10,6 kareden az bırakacaksa bulucu 12,5 kare alır. Kare hızı kayıt sırasında değişen bir videoda sürüm 0.2 saniyede 9,4 kare alıyordu.
- **Eksik ölçüm:** Bulucu kısa bir videoda ölçemediği değeri `null` yazar. Ses payını görüntünün uzunluğuna göre hesaplar.

Geliştirici bu kuralları da yalnız ilk iki setin kopyalarında seçti, kodu 29 Aralık 2026'da dondurdu (commit `90118cb`) ve 3. ve 4. setteki sonuçlara ancak sonra baktı. O sonuçlardan sonra sürüm 0.3'te hiçbir şeyi değiştirmedi.

Geliştirici sürüm 0.2'nin ve sürüm 0.3'ün neyi düzelteceğine önceki sürümün 3. ve 4. setteki bozulmuş kopyalarına bakarak karar verdi. İki sürümün o setlerdeki sayıları bu yüzden temiz bir test sonucu olmaz.

Bulucu kapalı setlerde de bütün dosyanın düzeylerini okur: salonun ses düzeyini ve oyuncuların karede durduğu yeri. Bu bilgi etiket içermez. Canlı bir yayında o bilgi yoktur.

Sürüm 0.1'in paketteki kodu (commit `0e8682b`) dondurulmuş kodun yeniden yazılmış hâlidir. Geliştirici paketin komutunu videonun tamamında üç girdiyle çalıştırdı. Komut dondurulmuş kodun önerilerini üçünde de milisaniyesine kadar aynı verdi (176, 177 ve 179 öneri).

## Ölçümü yeniden yapma

Önce depo kökünde `pip install -e ml` komutunu çalıştırın. Öbür komutlar `ml/` klasöründen çalışır ve `ffmpeg` ister. Geliştirici ölçümü ffmpeg 6.1.1 ile yaptı. Başka bir sürüm kareleri farklı çözebilir ve birkaç öneriyi değiştirebilir.

Komutlar paketin bugünkü sürümünü, yani sürüm 0.3'ü çalıştırır. Sürüm 0.1'in sayılarını isteyen kişi `git worktree add ../volleystat-0.1 0e8682b` komutuyla o commit'i ayrı bir klasöre açar ve komutları o klasörün `ml/` dizininde çalıştırır.

`D` videonun ve tahminlerin duracağı klasördür ve deponun dışında kalır. `md5sum` çıktısı yukarıdaki özetle aynı olmalıdır. Görüntüyü okuyan her koşu dört çekirdekli ortak bir makinede 10 ile 12 dakika, yalnız ses koşusu 1 dakika sürdü.

```bash
D=/tmp/fixed; mkdir -p "$D"
curl -L -o "$D/FIXED1.mp4" "https://archive.org/download/PartidoContraLicorsArta1/Partido%20contra%20licors%20Arta%281%29.MP4"
md5sum "$D/FIXED1.mp4"

python -m volleystat_ml segment "$D/FIXED1.mp4" --out "$D/FIXED1.today.json"
for inputs in both picture sound; do
  python -m volleystat_ml segment-fixed-camera "$D/FIXED1.mp4" --inputs $inputs --out "$D/FIXED1.$inputs.json"
done

T=measurements/fixed_camera_1
python -m volleystat_ml validate-labels "$T/FIXED1.labels.json"
for run in today both picture sound; do
  python -m volleystat_ml evaluate --gold "$T/FIXED1.labels.json" --pred "$D/FIXED1.$run.json"
  for set in 1 2 3 4; do
    python -m volleystat_ml check-result --result "$T/FIXED1_set$set.official.json" --pred "$D/FIXED1.$run.json"
  done
done
```

`evaluate` komutu bütün dosyayı karşılaştırır ve geliştirme setlerini de sayar. Bu yüzden onun toplamı bir test sonucu değildir (görüntü ve sesle sürüm 0.1'de 175 rallinin 162'si, sürüm 0.3'te 163'ü). Set başına sayıları aşağıdaki kod verir. Kod bir öneriyi, orta noktası setin ilk servisi ile son topu arasındaysa o sete sayar:

```bash
python - "$D" <<'EOF'
import json, os, sys
from volleystat_ml.metrics import evaluate_boundaries as compare

rallies = json.load(open("measurements/fixed_camera_1/FIXED1.labels.json"))["rallies"]
sets = {n: [(r["startMs"], r["endMs"]) for r in rallies if r["setNumber"] == n] for n in (1, 2, 3, 4)}
touch = lambda a, b: a[0] < b[1] and a[1] > b[0]
for name in ("both", "picture", "sound", "silent"):
    path = f"{sys.argv[1]}/FIXED1.{name}.json"
    if not os.path.exists(path):
        continue
    proposals = [(p["startMs"], p["endMs"]) for p in json.load(open(path))["rallies"]]
    inside = lambda p, n: sets[n][0][0] <= (p[0] + p[1]) / 2 <= sets[n][-1][1]
    for numbers in ((1,), (2,), (3,), (4,), (1, 2), (3, 4)):
        labelled = [r for n in numbers for r in sets[n]]
        proposed = [p for p in proposals if any(inside(p, n) for n in numbers)]
        result = compare(labelled, proposed, 1000)
        print(name, "| sets", *numbers, "| labels", len(labelled), "| proposals", len(proposed), "| found", result.tp,
              "| within 0.5 s", compare(labelled, proposed, 500).tp, "| within 2 s", compare(labelled, proposed, 2000).tp,
              "| rallies no proposal touches", sum(not any(touch(p, r) for p in proposed) for r in labelled),
              "| start error median, p90", round(result.median_abs_start_error_ms), round(result.p90_abs_start_error_ms),
              "| end error", round(result.median_abs_end_error_ms), round(result.p90_abs_end_error_ms), "| F1", round(result.f1, 3))
    for text, labelled in (("before", sets[1] + sets[2]), ("after", sets[3] + sets[4])):
        part = [p for p in proposals if (p[0] > sets[2][-1][1]) == (text == "after")]
        print(name, "|", text, "the end of set 2, breaks included | proposals", len(part),
              "| touch no rally", sum(not any(touch(p, r) for r in labelled) for p in part))
EOF
```

## Sonuç

Ölçüm bir öneriyi, başlangıcı ve bitişi rallinin sınırlarından ayrı ayrı en çok 1000 ms uzaktaysa bulunan ralli sayar.

| Bulucu | Girdi | Kapalı setler (87 ralli): bulunan | Setlerin içindeki öneri | F1 (setlerin içi) | F1 (aralar dahil) | Geliştirme setleri (88 ralli): bulunan / öneri |
|---|---|---|---|---|---|---|
| `ball-in-the-air` 0.1 | görüntü ve ses | 76 | 88 | 0,869 | 0,869 | 86 / 88 |
| `ball-in-the-air` 0.1 | yalnız görüntü | 60 | 83 | 0,706 | 0,674 | 67 / 85 |
| `ball-in-the-air` 0.1 | yalnız ses | 48 | 88 | 0,549 | 0,549 | 63 / 91 |
| `ball-in-the-air` 0.3 | görüntü ve ses | 76 | 87 | 0,874 | 0,854 | 87 / 88 |
| `ball-in-the-air` 0.3 | yalnız görüntü | 66 | 89 | 0,750 | 0,729 | 68 / 87 |
| `ball-in-the-air` 0.3 | yalnız ses | 44 | 86 | 0,509 | 0,509 | 64 / 87 |
| `motion-baseline` 0.2 | görüntü | 0 | 0 | yok, bulucu öneri vermedi | yok | 0 / 0 |

"Setlerin içindeki öneri" ve ilk F1 yalnız setlerin ilk servisi ile son topu arasındaki önerileri sayar. İkinci F1 2. setten sonraki bütün önerileri sayar, yani iki set arasındaki öneriyi de yanlış sayar. Kullanıcı bütün videoda ikinci sayının anlattığı durumu görür.

Yalnız sürüm 0.1'in kapalı setlerdeki satırları temiz bir testin sonucudur. Geliştirme setlerinin sayısı bir test sonucu değildir, çünkü geliştirici ayarları o setlere bakarak seçti. Sürüm 0.3 satırlarının hiçbiri test sonucu değildir. Sürüm 0.2 değişmeyen videoda sürüm 0.3 ile üç girdide de milisaniyesine kadar aynı önerileri verdi (180, 183 ve 173 öneri).

`motion-baseline` `NO_SEPARATION` durumuyla bitti: Hareketli düzeyin durgun düzeye oranı 1,66 çıktı ve bulucu en az 3,0 ister. Geliştirici bu sınırı kaldırınca (`--min-contrast-ratio 1.01`) bulucu kapalı setlerde 101 öneri verdi ve hiçbir ralliyi bulmadı. Geliştirici bulucunun bütün parametrelerini 1. ve 2. sete ayarlayınca bulucu kapalı setlerde 104 öneriyle 12 ralli buldu. O ayar şudur: `--smooth-window-ms 2000 --min-contrast-ratio 1.01 --enter-level 1.0 --exit-level 0.9 --merge-gap-ms 3000 --min-rally-ms 4000`.

Sürüm 0.1'in kapalı setlerdeki ayrıntıları:

| | Görüntü ve ses | Yalnız görüntü | Yalnız ses |
|---|---|---|---|
| 3. set (40 ralli): bulunan / öneri | 36 / 41 | 28 / 38 | 24 / 41 |
| 4. set (47 ralli): bulunan / öneri | 40 / 47 | 32 / 45 | 24 / 47 |
| 0,5 saniye içinde / 2 saniye içinde bulunan | 63 / 83 | 36 / 73 | 39 / 60 |
| Hiçbir önerinin dokunmadığı ralli | 1 | 7 | 5 |
| 2. setten sonraki bütün öneriler, aralar dahil | 88 | 91 | 88 |
| Bunlardan hiçbir ralliye dokunmayan | 1 | 11 | 5 |
| Bulunan rallilerde başlangıç hatası, medyan / 90. yüzdelik | 36 / 569 ms | 170 / 642 ms | 26 / 386 ms |
| Bulunan rallilerde bitiş hatası, medyan / 90. yüzdelik | 235 / 469 ms | 295 / 680 ms | 196 / 474 ms |

Görüntü ve ses birlikte 87 rallinin 11'inde yanıldı: Bulucu bir ralliye hiç dokunmadı, bir ralliyi ikiye böldü ve dokuz rallide bir sınırı 1 saniyeden çok kaydırdı.

Sürüm 0.3'ün aynı setlerdeki ayrıntıları (temiz test sonucu değildir):

| | Görüntü ve ses | Yalnız görüntü | Yalnız ses |
|---|---|---|---|
| 3. set (40 ralli): bulunan / öneri | 37 / 40 | 31 / 41 | 23 / 41 |
| 4. set (47 ralli): bulunan / öneri | 39 / 47 | 35 / 48 | 21 / 45 |
| 0,5 saniye içinde / 2 saniye içinde bulunan | 63 / 85 | 40 / 77 | 35 / 54 |
| Hiçbir önerinin dokunmadığı ralli | 1 | 3 | 7 |
| 2. setten sonraki bütün öneriler, aralar dahil | 91 | 94 | 86 |
| Bunlardan hiçbir ralliye dokunmayan | 5 | 10 | 4 |
| Bulunan rallilerde başlangıç hatası, medyan / 90. yüzdelik | 46 / 537 ms | 115 / 690 ms | 30 / 464 ms |
| Bulunan rallilerde bitiş hatası, medyan / 90. yüzdelik | 235 / 464 ms | 320 / 670 ms | 271 / 481 ms |

`check-result` komutunun sürüm 0.1 için saydığı öneriler:

| Set | Tabeladaki sayı | Görüntü ve ses | Yalnız görüntü | Yalnız ses |
|---|---|---|---|---|
| 1 (bir ralli tekrar oynandı) | 43 | 44 | 42 | 44 |
| 2 | 44 | 44 | 43 | 47 |
| 3 | 40 | 41 | 38 | 41 |
| 4 | 47 | 47 | 45 | 47 |

Sürüm 0.3 görüntü ve sesle setlerde sırayla 44, 44, 40 ve 47 öneri verdi.

Sürüm 0.1 yalnız sesle 4. sette 47 sayıya karşı 47 öneri verdi ve 47 rallinin yalnız 24'ünü buldu. Eşit bir adet sınırların doğru olduğunu göstermez.

## Aynı maçın bozulmuş kopyaları

Geliştirici videonun iki yarısını ayrı ayrı bozdu ve sürüm 0.1 ile 0.3'ü aynı kopyalarda çalıştırdı. İlk yarı 1. ve 2. seti, ikinci yarı 3. ve 4. seti taşır. Kesim 3290. saniyededir. Bütün kopyalar tek bir kayıttan gelir. Kopyalar bulucuyu neyin bozduğunu gösterir. Bulucunun başka bir videoda kaç ralli bulacağını göstermez.

Her hücre sırayla dört sayı verir: bulunan ralli, setlerin arasındakiler dahil bütün öneriler, parantezde hiçbir ralliye dokunmayan öneriler ve F1. Buradaki F1 aralardaki önerileri de yanlış sayar. Sürüm 0.2 bu bölümün ilk üç tablosundaki kopyalarda sürüm 0.3 ile aynı sayıları verdi.

3. ve 4. set (87 ralli). Sürüm 0.3 sütunları temiz bir test sonucu değildir:

| Kopya | Görüntü ve ses, 0.1 | Görüntü ve ses, 0.3 | Yalnız görüntü, 0.1 | Yalnız görüntü, 0.3 |
|---|---|---|---|---|
| Değişmeyen kopya (`same`) | 76 / 88 (1) 0,869 | 77 / 93 (6) 0,856 | 61 / 91 (11) 0,685 | 66 / 94 (9) 0,729 |
| Kamera 1280 pikselde en çok 2,5 piksel sallanır (`sway`) | 43 / 61 (0) 0,581 | 79 / 94 (7) 0,873 | 6 / 23 (5) 0,109 | 65 / 100 (14) 0,695 |
| Kamera yavaşça yaklaşık 1 piksel sallanır (`sway1px`) | 70 / 86 (1) 0,809 | 76 / 93 (6) 0,844 | 51 / 86 (11) 0,590 | 65 / 95 (10) 0,714 |
| Kamera sağa sola 0,14 derece yatar (`roll`) | 79 / 90 (4) 0,893 | 78 / 93 (6) 0,867 | 61 / 91 (9) 0,685 | 65 / 97 (12) 0,707 |
| Biri ayağa dakikada bir çarpar (`bumps`) | 71 / 91 (4) 0,798 | 77 / 94 (7) 0,851 | 62 / 93 (11) 0,689 | 62 / 95 (10) 0,681 |
| Parlaklık yarıya iner, görüntü grenlenir (`grain`) | 48 / 94 (9) 0,530 | 77 / 93 (6) 0,856 | 20 / 85 (12) 0,233 | 66 / 99 (14) 0,710 |
| Parlaklık yarıya iner, gren çok artar (`more_grain`) | 42 / 67 (4) 0,545 | 72 / 95 (9) 0,791 | 0 / 12 (8) 0,000 | 55 / 101 (19) 0,585 |
| Parlaklık yarıya iner (`half`) | 77 / 92 (4) 0,860 | 77 / 94 (7) 0,851 | 58 / 91 (10) 0,652 | 64 / 100 (15) 0,684 |
| Parlaklık üç saniyede bir yüzde 3 artıp azalır (`flicker`) | 62 / 96 (9) 0,678 | 77 / 92 (5) 0,860 | 45 / 92 (12) 0,503 | 68 / 95 (10) 0,747 |
| Parlaklık üç saniyede bir yüzde 1 artıp azalır (`expo1`) | 76 / 91 (4) 0,854 | 76 / 92 (5) 0,849 | 57 / 89 (9) 0,648 | 67 / 95 (10) 0,736 |
| Parlaklık 20 saniyede bir yüzde 6 sıçrar (`step`) | 75 / 93 (5) 0,833 | 77 / 93 (6) 0,856 | 58 / 91 (11) 0,652 | 66 / 94 (9) 0,729 |
| Top ve oyuncular yüzde 20 küçülür (`small`) | 51 / 83 (2) 0,600 | 73 / 92 (6) 0,816 | 11 / 41 (6) 0,172 | 55 / 92 (12) 0,615 |
| Kare yüzde 80'ine kırpılır (`crop80`) | 77 / 94 (7) 0,851 | 77 / 93 (6) 0,856 | 70 / 95 (10) 0,769 | 65 / 95 (9) 0,714 |
| Kare yüzde 70'ine kırpılır (`crop70`) | 77 / 92 (7) 0,860 | 73 / 95 (8) 0,802 | 68 / 95 (11) 0,747 | 62 / 96 (10) 0,678 |
| Ayna görüntüsü (`mirror`) | 76 / 88 (1) 0,869 | 77 / 93 (6) 0,856 | 61 / 91 (11) 0,685 | 65 / 94 (9) 0,718 |
| Kare 3 derece eğilir (`tilt`) | 75 / 90 (3) 0,847 | 81 / 93 (6) 0,900 | 61 / 91 (9) 0,685 | 64 / 95 (9) 0,703 |
| 1920x1080 (`1080`) | 76 / 88 (1) 0,869 | 76 / 92 (5) 0,849 | 60 / 87 (7) 0,690 | 67 / 93 (8) 0,744 |
| 1920x1080, saniyede 30 kare, hafif gren (`1080p30`) | 75 / 90 (3) 0,847 | 76 / 95 (8) 0,835 | 55 / 93 (12) 0,611 | 62 / 94 (10) 0,685 |
| 640x360 (`360`) | 77 / 87 (1) 0,885 | 78 / 92 (5) 0,872 | 62 / 87 (7) 0,713 | 66 / 96 (11) 0,721 |
| Saniyede 30 kare, yinelenen kareler (`30dup`) | 77 / 90 (4) 0,870 | 75 / 95 (8) 0,824 | 59 / 91 (10) 0,663 | 61 / 94 (10) 0,674 |
| 640x360, saniyede 30 kare, karışan kareler (`30mix`) | 77 / 90 (4) 0,870 | 76 / 96 (9) 0,831 | 61 / 91 (9) 0,685 | 61 / 98 (13) 0,659 |

1. ve 2. set (88 ralli). Geliştirici bütün sürümleri bu setlerle kurdu ve 0.1'den sonraki sürümleri kurarken bu kopyalara da baktı:

| Kopya | Görüntü ve ses, 0.1 | Görüntü ve ses, 0.3 | Yalnız görüntü, 0.1 | Yalnız görüntü, 0.3 |
|---|---|---|---|---|
| Değişmeyen kopya (`same`) | 87 / 89 (1) 0,983 | 86 / 89 (1) 0,972 | 67 / 86 (1) 0,770 | 69 / 89 (3) 0,780 |
| Kamera 1280 pikselde en çok 2,5 piksel sallanır (`sway`) | 41 / 62 (0) 0,547 | 84 / 89 (1) 0,949 | 1 / 8 (2) 0,021 | 68 / 91 (4) 0,760 |
| Kamera yavaşça yaklaşık 1 piksel sallanır (`sway1px`) | 59 / 82 (0) 0,694 | 85 / 89 (2) 0,960 | 23 / 64 (2) 0,303 | 67 / 91 (5) 0,749 |
| Kamera sağa sola 0,14 derece yatar (`roll`) | 84 / 90 (3) 0,944 | 85 / 88 (1) 0,966 | 68 / 89 (5) 0,768 | 66 / 88 (4) 0,750 |
| Biri ayağa dakikada bir çarpar (`bumps`) | 80 / 88 (1) 0,909 | 85 / 88 (1) 0,966 | 65 / 87 (3) 0,743 | 72 / 91 (4) 0,804 |
| Parlaklık yarıya iner, görüntü grenlenir (`grain`) | 53 / 91 (6) 0,592 | 84 / 90 (2) 0,944 | 25 / 91 (12) 0,279 | 64 / 92 (7) 0,711 |
| Parlaklık yarıya iner, gren çok artar (`more_grain`) | 43 / 71 (3) 0,541 | 80 / 90 (4) 0,899 | 1 / 21 (6) 0,018 | 60 / 89 (6) 0,678 |
| Parlaklık yarıya iner (`half`) | 85 / 90 (2) 0,955 | 84 / 90 (3) 0,944 | 63 / 92 (6) 0,700 | 61 / 93 (8) 0,674 |
| Parlaklık üç saniyede bir yüzde 3 artıp azalır (`flicker`) | 63 / 95 (5) 0,689 | 87 / 90 (2) 0,978 | 46 / 98 (10) 0,495 | 65 / 91 (5) 0,726 |
| Parlaklık üç saniyede bir yüzde 1 artıp azalır (`expo1`) | 81 / 90 (2) 0,910 | 84 / 89 (1) 0,949 | 61 / 94 (8) 0,670 | 68 / 88 (3) 0,773 |
| Parlaklık 20 saniyede bir yüzde 6 sıçrar (`step`) | 83 / 87 (0) 0,949 | 84 / 88 (1) 0,955 | 64 / 83 (1) 0,749 | 69 / 88 (2) 0,784 |
| Top ve oyuncular yüzde 20 küçülür (`small`) | 47 / 73 (1) 0,584 | 79 / 89 (2) 0,893 | 3 / 25 (4) 0,053 | 64 / 86 (3) 0,736 |
| Kare yüzde 80'ine kırpılır (`crop80`) | 85 / 89 (1) 0,960 | 85 / 90 (2) 0,955 | 67 / 89 (3) 0,757 | 65 / 93 (6) 0,718 |
| Kare yüzde 70'ine kırpılır (`crop70`) | 82 / 90 (3) 0,921 | 81 / 93 (5) 0,895 | 65 / 93 (5) 0,718 | 63 / 96 (9) 0,685 |
| Ayna görüntüsü (`mirror`) | 86 / 88 (1) 0,977 | 86 / 89 (1) 0,972 | 66 / 85 (1) 0,763 | 68 / 89 (3) 0,768 |
| Kare 3 derece eğilir (`tilt`) | 87 / 90 (2) 0,978 | 84 / 90 (3) 0,944 | 71 / 88 (2) 0,807 | 66 / 94 (6) 0,725 |
| 1920x1080 (`1080`) | 86 / 89 (1) 0,972 | 84 / 90 (2) 0,944 | 64 / 87 (3) 0,731 | 68 / 89 (4) 0,768 |
| 1920x1080, saniyede 30 kare, hafif gren (`1080p30`) | 76 / 92 (3) 0,844 | 85 / 88 (0) 0,966 | 59 / 96 (11) 0,641 | 70 / 89 (2) 0,791 |
| 640x360 (`360`) | 86 / 89 (1) 0,972 | 85 / 89 (1) 0,960 | 67 / 84 (1) 0,779 | 66 / 89 (4) 0,746 |
| Saniyede 30 kare, yinelenen kareler (`30dup`) | 76 / 92 (2) 0,844 | 85 / 90 (2) 0,955 | 61 / 96 (9) 0,663 | 70 / 91 (4) 0,782 |
| 640x360, saniyede 30 kare, karışan kareler (`30mix`) | 82 / 89 (2) 0,927 | 84 / 89 (1) 0,949 | 68 / 92 (6) 0,756 | 72 / 90 (3) 0,809 |

Sesi değiştirilmiş kopyalar, görüntü ve sesle:

| Ses | 3. ve 4. set, 0.1 | 3. ve 4. set, 0.3 | 1. ve 2. set, 0.1 | 1. ve 2. set, 0.3 |
|---|---|---|---|---|
| Kayıt 20 dB kısık | 76 / 88 (1) 0,869 | 77 / 93 (6) 0,856 | 87 / 89 (1) 0,983 | 86 / 89 (1) 0,972 |
| Kayıt 20 dB yüksek ve kırpılmış | 61 / 84 (1) 0,713 | 65 / 92 (7) 0,726 | 73 / 87 (1) 0,834 | 76 / 89 (1) 0,859 |
| Salon kadar yüksek beyaz gürültü | 71 / 83 (1) 0,835 | 77 / 93 (7) 0,856 | 79 / 87 (1) 0,903 | 79 / 87 (1) 0,903 |
| Salondan 10 dB yüksek beyaz gürültü | 57 / 72 (0) 0,717 | 65 / 90 (8) 0,734 | 67 / 83 (1) 0,784 | 69 / 83 (1) 0,807 |
| Salondan 20 dB yüksek beyaz gürültü | 55 / 71 (0) 0,696 | 66 / 94 (9) 0,729 | 63 / 81 (1) 0,746 | 69 / 89 (3) 0,780 |
| Yan sahadan dakikada 1 düdük | 69 / 88 (1) 0,789 | 73 / 96 (8) 0,798 | 80 / 92 (2) 0,889 | 79 / 90 (2) 0,888 |
| Yan sahadan dakikada 3 düdük | 55 / 98 (9) 0,595 | 66 / 101 (11) 0,702 | 66 / 99 (5) 0,706 | 73 / 94 (6) 0,802 |
| Dakikada bir 0,7 saniyelik düdük | 68 / 94 (7) 0,751 | 73 / 95 (8) 0,802 | 80 / 90 (1) 0,899 | 83 / 89 (1) 0,938 |
| Ses 0,2 saniye geç | 74 / 88 (1) 0,846 | 78 / 92 (5) 0,872 | 81 / 89 (1) 0,915 | 82 / 89 (1) 0,927 |
| 3,4 kHz üstü yok | 65 / 87 (0) 0,747 | 71 / 93 (7) 0,789 | 73 / 90 (2) 0,820 | 76 / 90 (2) 0,854 |
| Ses kaydı bütünüyle sessiz (`silent`) | 55 / 71 (0) 0,696 | 66 / 94 (9) 0,729 | 63 / 81 (1) 0,746 | 69 / 89 (3) 0,780 |
| Ses kaydın ortasında kesilir | 50 / 87 (2) 0,575 | 73 / 96 (9) 0,798 | 49 / 91 (1) 0,547 | 75 / 91 (3) 0,838 |
| Ses kaydın ortasında başlar | 47 / 85 (4) 0,547 | 70 / 91 (6) 0,787 | 54 / 92 (4) 0,600 | 80 / 87 (1) 0,914 |

Tablolar şunları gösterir:

- **Değişmeyen kopya:** İki sürüm görüntü ve sesle neredeyse aynı sayıda ralli bulur. Sürüm 0.3 3. ve 4. setin dışındaki aralarda beş öneri verir, sürüm 0.1 orada hiç öneri vermez. F1 bu yüzden 0,869'dan 0,856'ya iner. Ayna görüntüsü ve başka çözünürlükler aynı kaybı gösterir. Yalnız görüntüyle sürüm 0.3 beş ralli daha bulur.
- **Büyük kazanç:** Sallanan kamera, gren, titreyen parlaklık ve küçük top sürüm 0.1'i çok bozar. Sürüm 0.3 bu kopyalarda değişmeyen kopyaya yakın kalır. Çok grenli kopyada ve küçük topta yalnız görüntüyle yine belirgin kayıp vardır.
- **Kayıp:** Yüzde 70'e kırpılmış kopyada sürüm 0.3, sürüm 0.1'den az ralli bulur. Yüzde 80'e kırpılmış kopyada yalnız görüntüyle de az bulur.
- **Ses:** Kaydın bir yarısında ses yoksa sürüm 0.1 rallilerin yarısına yakınını kaçırır. Sürüm 0.3 o yarıda görüntüyü kullanır ve kaybın çoğunu giderir.
- **Yalnız ses:** Sürüm 0.3 yalnız sesle 3. ve 4. sette 44 ralli bulur. Sürüm 0.1 48 ralli bulmuştu. Salon kadar yüksek bir gürültü yalnız sesi işe yaramaz hâle getirir: Sürüm 0.3 o kopyada 87 rallinin hiçbirini, sürüm 0.1 yalnız birini buldu. Gürültü salondan 10 dB yüksekken iki sürüm de hiç ralli bulmadı. Sesin 3,4 kHz üstü yoksa sürüm 0.3 21, sürüm 0.1 36 ralli buldu (1. ve 2. sette 39 ve 44).

Sürüm 0.1 bu durumların hiçbirini fark etmez ve hepsinde `OK` durumuyla biter. Sürüm 0.3 `sway` kopyasında `CAMERA_SWAYS`, `more_grain` kopyasında `GRAINY_PICTURE`, sessiz kopyada `NO_SOUND` kodunu yazar. Parlaklığın titremesi, küçük top ve ayağa çarpma için bir kod yazmaz.

Sürüm 0.3 kırpılmış yüksek ses ve yan sahadan gelen sık düdük için de kod yazmaz. 3. ve 4. sette bu kopyalarda 65 ve 66 ralli buldu (92 ve 101 öneri). Sessiz kopyada da 66 ralli buldu (94 öneri), yani bozuk ses orada hiçbir şey kazandırmadı ve çıktı bunu söylemedi. Salondan 10 dB yüksek gürültüde sürüm 0.3 3. ve 4. sette `NO_WHISTLE` yazdı, 1. ve 2. sette hiçbir kod yazmadı (88 rallinin 69'u, sessiz kopyadaki kadar).

Kopyaları ve sayıları aşağıdaki komutlar üretir. Beş kayıpsız dosya yaklaşık 7 GB yer tutar ve `ffmpeg` onları ortak bir makinede yaklaşık 16 dakikada yazdı.

```bash
S="scale=320:180:flags=area,setsar=1,format=gray"
E="-map 0:a -c:v ffv1 -c:a pcm_s16le -ac 1 -ar 16000"
ffmpeg -ss 3290 -i "$D/FIXED1.mp4" -filter_complex "
  [0:v]setpts=PTS-STARTPTS,fps=12.5:round=up,split=5[a][b][c][d][e];
  [a]$S[same];
  [b]crop=1264:704:x='8+1.5*sin(2*PI*0.23*t)+1.0*sin(2*PI*0.9*t)':y='8+1.0*sin(2*PI*0.31*t)':exact=1,$S[sway];
  [c]lutyuv=y=val*0.5,noise=c0s=5:c0f=t,$S[grain];
  [d]lutyuv=y=val*0.5,noise=c0s=14:c0f=t,$S[more_grain];
  [e]eq=brightness='0.03*sin(2*PI*t/3)':eval=frame,$S[flicker]" \
  -map "[same]" $E "$D/same.mkv" -map "[sway]" $E "$D/sway.mkv" -map "[grain]" $E "$D/grain.mkv" \
  -map "[more_grain]" $E "$D/more_grain.mkv" -map "[flicker]" $E "$D/flicker.mkv"
for copy in same sway grain more_grain flicker; do
  for inputs in both picture; do
    python -m volleystat_ml segment-fixed-camera "$D/$copy.mkv" --inputs $inputs --out "$D/$copy.$inputs.json"
  done
done

ffmpeg -i "$D/FIXED1.mp4" -map 0:v -map 0:a -c:v copy -af volume=0 "$D/silent.mp4"
python -m volleystat_ml segment-fixed-camera "$D/silent.mp4" --video-id FIXED1 --out "$D/FIXED1.silent.json"

python - "$D" <<'EOF'
import json, sys
from volleystat_ml.metrics import evaluate_boundaries

CUT_MS = 3_290_000  # the copies start here
rallies = json.load(open("measurements/fixed_camera_1/FIXED1.labels.json"))["rallies"]
sealed = [(r["startMs"], r["endMs"]) for r in rallies if r["setNumber"] > 2]
for copy in ("same", "sway", "grain", "more_grain", "flicker"):
    for inputs in ("both", "picture"):
        document = json.load(open(f"{sys.argv[1]}/{copy}.{inputs}.json"))
        proposals = [(p["startMs"] + CUT_MS, p["endMs"] + CUT_MS) for p in document["rallies"]]
        print(copy, inputs, "| status", document["status"], "| proposals", len(proposals),
              "| found", evaluate_boundaries(sealed, proposals, 1000).tp,
              "| touch no rally", sum(not any(p[0] < r[1] and p[1] > r[0] for r in sealed) for p in proposals))
EOF
```

`setsar=1` kırpılan kopyadan piksel oranı etiketini siler. Sürüm 0.3 bu etiketi okur ve kareyi oynatıcının gösterdiği genişliğe getirir. Etiketi silinmeyen bir `sway` dosyasında sürüm 0.2 kareyi 320 yerine 324 piksel genişlikte okudu ve 79 ve 65 yerine 78 ve 67 ralli buldu (görüntü ve ses, yalnız görüntü). Bu kadar küçük bir değişiklik sonucu bir iki ralli oynatır. Tablolardaki bir iki rallilik fark bu yüzden bir sürümün daha iyi olduğunu göstermez.

Sessiz kopya dosyanın tamamını kapsar. Onun sayılarını "Ölçümü yeniden yapma" bölümündeki kod verir (`FIXED1.silent.json`). Yukarıdaki ses tablosu yarım dosyaları karşılaştırır ve bu yüzden bir iki ralli farklıdır.

1. ve 2. setin kopyaları için `-ss 3290` yerine `-t 3290` yazın, `CUT_MS` değerini 0 yapın ve `r["setNumber"] < 3` koşulunu kullanın. Öbür görüntü kopyaları `sway` satırındaki süzgecin yerine şu süzgeçleri kullanır:

| Kopya | Süzgeç |
|---|---|
| `sway1px` | `crop=1264:704:x='8+0.5+0.7*sin(2*PI*0.23*t)':y=8:exact=1` |
| `roll` | `rotate='0.0025*sin(2*PI*0.4*t)':c=black,crop=1256:704:12:8` |
| `bumps` | `crop=1264:704:x='8+4*sin(2*PI*4*t)*exp(-3*mod(t,60))':y='8+2*sin(2*PI*5*t)*exp(-3*mod(t,60))':exact=1` |
| `half` | `lutyuv=y=val*0.5` |
| `expo1` | `eq=brightness='0.01*sin(2*PI*t/3)':eval=frame` |
| `step` | `eq=brightness='0.06*gt(mod(t,40),20)':eval=frame` |
| `small` | `scale=1024:576:flags=bicubic,pad=1280:720:128:144:color=gray` |
| `crop80` | `crop=1024:576:230:144` |
| `crop70` | `crop=896:504:330:200` |
| `mirror` | `hflip` |
| `tilt` | `rotate=3*PI/180:c=black` |
| `1080` | `scale=1920:1080:flags=bicubic` |
| `360` | `scale=640:360:flags=bicubic` |

Bu belge saniyede 30 karelik üç kopyanın ve ses kopyalarının komutlarını vermez.

### Kameranın önünden geçen kişi ve yeri değişen ayak

Geliştirici 29 Aralık 2026'da aynı iki yarıdan başka kopyalar da üretti. Bu kopyalarda bir kişi kameranın önünden geçer, biri ayağa sertçe çarpar ya da ayağın yerini değiştirir. Sürüm 0.2 bu kopyaların bir bölümünde rallilerin çoğunu kaçırdı ya da videoyu yanlış bir nedenle reddetti. Sürüm 0.3 bu yüzden oluştu. Hücreler yukarıdaki tablolarla aynı dört sayıyı verir.

3. ve 4. set (87 ralli). Sürüm 0.3 sütunları temiz bir test sonucu değildir:

| Kopya | Görüntü ve ses, 0.1 | Görüntü ve ses, 0.3 | Yalnız görüntü, 0.1 | Yalnız görüntü, 0.3 |
|---|---|---|---|---|
| Değişmeyen görüntü, 640x360 (`same`) | 77 / 88 (1) 0,880 | 78 / 92 (5) 0,872 | 61 / 89 (9) 0,693 | 66 / 95 (10) 0,725 |
| Bir kişi 12 saniye boyunca kameranın hemen önünde gidip gelir (`front12`) | 77 / 88 (1) 0,880 | 78 / 91 (4) 0,876 | 61 / 89 (9) 0,693 | 66 / 95 (10) 0,725 |
| Biri 300 saniyede bir kameranın önünden geçer (2 saniye) (`pass300`) | 75 / 86 (1) 0,867 | 74 / 90 (6) 0,836 | 58 / 83 (8) 0,682 | 61 / 90 (9) 0,689 |
| Biri 150 saniyede bir geçer (`pass150`) | 72 / 83 (0) 0,847 | 70 / 91 (7) 0,787 | 54 / 75 (6) 0,667 | 59 / 86 (9) 0,682 |
| Biri 60 saniyede bir geçer (`pass60`) | 61 / 87 (4) 0,701 | 60 / 89 (10) 0,682 | 36 / 75 (11) 0,444 | 46 / 84 (15) 0,538 |
| Bir dakika boyunca üç saniyede bir biri geçer (`teams`) | 78 / 88 (1) 0,891 | 78 / 92 (5) 0,872 | 61 / 89 (9) 0,693 | 66 / 95 (10) 0,725 |
| Biri ayağa dakikada bir sertçe çarpar (0,3 saniye, 1280 pikselde 22 piksel) (`knock60`) | 73 / 91 (4) 0,820 | 77 / 92 (5) 0,860 | 59 / 90 (10) 0,667 | 65 / 94 (8) 0,718 |
| Biri ayağa 20 saniyede bir sertçe çarpar (`knock20`) | 34 / 56 (1) 0,476 | 77 / 91 (4) 0,865 | 0 / 0 (0) 0,000 | 65 / 94 (8) 0,718 |
| Biri ayağı bir kez çevirir, salon yana kısa kenarın yüzde 44'ü kadar kayar (`tripod`) | 59 / 93 (12) 0,656 | 79 / 95 (9) 0,868 | 36 / 79 (21) 0,434 | 67 / 98 (13) 0,724 |
| Salon yana kısa kenarın yüzde 14'ü kadar kayar (`tripod_mid`) | 81 / 90 (5) 0,915 | 79 / 94 (8) 0,873 | 59 / 89 (9) 0,670 | 64 / 95 (10) 0,703 |
| Salon yana kısa kenarın yüzde 5'i kadar kayar (`tripod_small`) | 79 / 89 (4) 0,898 | 77 / 93 (6) 0,856 | 65 / 96 (13) 0,710 | 63 / 97 (10) 0,685 |
| Kamera bir kez yüzde 10 yakınlaşır ve öyle kalır (`zoomin10`) | 78 / 90 (3) 0,881 | 76 / 93 (6) 0,844 | 59 / 90 (9) 0,667 | 66 / 97 (11) 0,717 |
| Saniyede 25 ve 12,5 kare birer dakika nöbetleşir (`vfr_half`) | 69 / 93 (4) 0,767 | 77 / 93 (6) 0,856 | 48 / 92 (15) 0,536 | 66 / 94 (9) 0,729 |

1. ve 2. set (88 ralli). Geliştirici sürüm 0.3'ün kurallarını bu setlerin benzer kopyalarıyla seçti:

| Kopya | Görüntü ve ses, 0.1 | Görüntü ve ses, 0.3 | Yalnız görüntü, 0.1 | Yalnız görüntü, 0.3 |
|---|---|---|---|---|
| Değişmeyen görüntü, 640x360 (`same`) | 85 / 89 (1) 0,960 | 86 / 89 (1) 0,972 | 66 / 88 (3) 0,750 | 70 / 89 (3) 0,791 |
| Bir kişi 12 saniye boyunca kameranın hemen önünde gidip gelir (`front12`) | 85 / 89 (1) 0,960 | 86 / 89 (1) 0,972 | 66 / 88 (3) 0,750 | 70 / 89 (3) 0,791 |
| Biri 300 saniyede bir kameranın önünden geçer (2 saniye) (`pass300`) | 82 / 89 (4) 0,927 | 84 / 87 (1) 0,960 | 64 / 85 (4) 0,740 | 65 / 90 (6) 0,730 |
| Biri 150 saniyede bir geçer (`pass150`) | 82 / 91 (6) 0,916 | 84 / 87 (1) 0,960 | 64 / 90 (9) 0,719 | 62 / 88 (7) 0,705 |
| Biri 60 saniyede bir geçer (`pass60`) | 74 / 86 (5) 0,851 | 74 / 81 (2) 0,876 | 46 / 69 (8) 0,586 | 50 / 78 (10) 0,602 |
| Bir dakika boyunca üç saniyede bir biri geçer (`teams`) | 86 / 89 (1) 0,972 | 86 / 89 (1) 0,972 | 67 / 86 (1) 0,770 | 70 / 87 (1) 0,800 |
| Biri ayağa dakikada bir sertçe çarpar (0,3 saniye, 1280 pikselde 22 piksel) (`knock60`) | 82 / 91 (3) 0,916 | 85 / 89 (1) 0,960 | 69 / 90 (6) 0,775 | 74 / 93 (5) 0,818 |
| Biri ayağa 20 saniyede bir sertçe çarpar (`knock20`) | 31 / 45 (0) 0,466 | 83 / 88 (1) 0,943 | 0 / 0 (0) 0,000 | 73 / 92 (4) 0,811 |
| Biri ayağı bir kez çevirir, salon yana kısa kenarın yüzde 44'ü kadar kayar (`tripod`) | 73 / 89 (2) 0,825 | 87 / 89 (1) 0,983 | 34 / 67 (3) 0,439 | 65 / 91 (5) 0,726 |
| Salon yana kısa kenarın yüzde 14'ü kadar kayar (`tripod_mid`) | 84 / 86 (0) 0,966 | 86 / 90 (2) 0,966 | 68 / 88 (5) 0,773 | 72 / 93 (5) 0,796 |
| Salon yana kısa kenarın yüzde 5'i kadar kayar (`tripod_small`) | 86 / 89 (1) 0,972 | 85 / 88 (2) 0,966 | 69 / 88 (3) 0,784 | 72 / 89 (3) 0,814 |
| Kamera bir kez yüzde 10 yakınlaşır ve öyle kalır (`zoomin10`) | 86 / 88 (0) 0,977 | 85 / 89 (3) 0,960 | 68 / 87 (3) 0,777 | 71 / 88 (3) 0,807 |
| Saniyede 25 ve 12,5 kare birer dakika nöbetleşir (`vfr_half`) | 77 / 90 (1) 0,865 | 86 / 89 (1) 0,972 | 52 / 88 (7) 0,591 | 69 / 89 (3) 0,780 |

Tablolar şunları gösterir:

- **Kameranın önündeki kişi:** Biri bir kez kameranın önünde oyalanırsa ya da bir takım bir dakika boyunca önünden geçerse sürüm 0.3 değişmeyen görüntüdeki kadar ralli bulur. Sürüm 0.1 de bu iki kopyada ralli kaybetmedi. O kusur sürüm 0.2'ye aitti.
- **Sık geçiş:** Biri dakikada bir geçerse sürüm 0.3 çok ralli kaçırır. 3. ve 4. sette görüntü ve sesle 78 yerine 60, yalnız görüntüyle 66 yerine 46 ralli buldu. Geçiş 150 saniyede bir olunca görüntü ve sesle 70 ralli buldu, sürüm 0.1 aynı kopyada 72 ralli bulmuştu. Bulucu sık geçiş için bir kod yazmaz.
- **Çarpma:** Ayağa 20 saniyede bir sertçe çarpan biri sürüm 0.1'i bozar (34 ralli, yalnız görüntüyle 0). Sürüm 0.3 bu kopyada 77 ve 65 ralli buldu.
- **Yeri değişen ayak:** Salon karede yana ya da aşağı kısa kenarın yüzde 5,6'sından çok kayarsa sürüm 0.3 `CAMERA_WAS_MOVED` kodunu yazar ve iki yeri ayrı işler. Daha küçük bir kaymayı fark etmez ve kod yazmaz. Yüzde 5 kayan kopyada 77 ralli buldu.
- **Yakınlaşma:** Kamera bir kez yüzde 10 yakınlaşıp öyle kalırsa bulucu bunu fark etmez ve kod yazmaz. Bu kopyada 76 ralli buldu.
- **Değişen kare hızı:** Sürüm 0.1 bu videodan saniyede 9,4 kare, sürüm 0.3 12,5 kare alır. Geliştirici paketin komutunu 3. ve 4. setin böyle yazılmış bir dosyasında da çalıştırdı. Komut görüntü ve sesle 78, yalnız görüntüyle 70 ralli buldu ve `FEW_PICTURES` kodunu yazdı. Dosya yeniden sıkıştırıldığı için bu sayılar tablodan biraz ayrılır.

Geliştirici kareyi önce `fps=12.5:round=up,scale=640:360:flags=area` ile küçülttü ve sonra tablodaki süzgeci uyguladı. Takımın geçişi, ayağın hareketi ve yakınlaşma 3. ve 4. setin kopyasında 1500., 1. ve 2. setin kopyasında 1700. saniyede başlar. Tablo 3. ve 4. setin değerlerini taşır:

| Kopya | Süzgeç |
|---|---|
| `front12` | `split[m][c];[c]crop=36:84:113:246,scale=210:490,crop=210:360:0:0[d];[m][d]overlay=eval=frame:y=0:x='if(between(t,10,22),200+110*sin(2*PI*0.4*t),-1000)'` |
| `pass150` | aynı, `x='if(lt(mod(t,150),2),-210+425*mod(t,150),-1000)'`. `pass300` ve `pass60` 150 yerine 300 ve 60 yazar. |
| `teams` | aynı, `x='if(between(t,1500,1560),-210+300*mod(t,3),-1000)'` |
| `knock60` | `perspective=x0='16+S':y0=9:x1='W-16+S':y1=9:x2='16+S':y2='H-9':x3='W-16+S':y3='H-9':sense=source:eval=frame:interpolation=cubic`, burada `S` yerine `if(lt(mod(on/12.5+5,60),0.32),11*sin(2*PI*4.2*on/12.5),0)` gelir. `knock20` 60 yerine 20 yazar. |
| `tripod` | `crop=512:288:x='if(lt(t,1500),0,128)':y='if(lt(t,1500),72,15)'` |
| `tripod_mid` | `crop=580:326:x='if(lt(t,1500),4,52)':y='if(lt(t,1500),30,4)'` |
| `tripod_small` | `crop=580:326:x='if(lt(t,1500),20,36)':y='if(lt(t,1500),24,12)'` |
| `zoomin10` | `perspective=x0='Z*W':y0='Z*H':x1='W-Z*W':y1='Z*H':x2='Z*W':y2='H-Z*H':x3='W-Z*W':y3='H-Z*H':sense=source:eval=frame`, burada `Z` yerine `if(gt(on,18750),0.05,0)` gelir. |
| `vfr_half` | `select='if(lt(mod(t,120),60),1,not(mod(n,2)))'`, kare küçültülmeden önce, `-fps_mode vfr` ile |

### Şebeke ışığının şeritleri

Şebekeyle yanıp sönen bir lamba saniyede 30 kare çeken telefonda karenin üstünden kayan yatay şeritler bırakabilir. `flicker` kopyası bütün karenin parlaklığını birlikte değiştirir ve bu şeritleri göstermez. Geliştirici 3. ve 4. setin saniyede 30 karelik kopyasına şerit ekledi ve saniyede 15 kareyi ölçtü. Süzgeç 320x180 piksellik karede `geq=lum='p(X,Y)*(1+0.01*sin(2*PI*(2.5*Y/H+100*T)))'` biçimindedir ve bu satır yüzde 1 gücünü verir. Hücreler aynı dört sayıyı taşır ve temiz bir test sonucu olmaz. Kimse şeritleri 1. ve 2. sette ölçmedi:

| Şeridin gücü | Sürüm 0.3 görüntü ve ses | Sürüm 0.3 yalnız görüntü | Sonuç |
|---|---|---|---|
| şerit yok | 76 / 95 (8) 0,835 | 60 / 92 (9) 0,670 | `OK` |
| yüzde 0,5 | 74 / 96 (9) 0,809 | 54 / 99 (14) 0,581 | `OK`, `GRAINY_PICTURE` |
| yüzde 1 | 70 / 105 (18) 0,729 | 51 / 112 (28) 0,513 | `OK`, `GRAINY_PICTURE` |
| yüzde 2 | ret olmasa 69 / 96 (7) 0,754 | ret olmasa 38 / 105 (16) 0,396 | `PICTURE_TOO_GRAINY` |
| yüzde 3 | ret olmasa 50 / 102 (15) 0,529 | ret olmasa 26 / 105 (30) 0,271 | `PICTURE_TOO_GRAINY` |

Bulucu şeritleri gren sanır. Yüzde 1 gücünde bile yalnız görüntüyle 28 öneri hiçbir ralliye dokunmadı. Hiçbir sürüm şeritleri görüntüden çıkarmaz. Kimse bulucuyu gerçekten şeritli bir kayıtta denemedi.

## Uygun olmayan video

Sürüm 0.3 üç durumda hiçbir ralli önermez ve kendi durum kodunu yazar. Geliştirici sınırları aşağıdaki dosyalara bakarak seçti. Bu yüzden tablo bulucunun başka videolarda doğru karar verdiğini göstermez.

| Durum | Ret sınırı | Sınır nasıl seçildi |
|---|---|---|
| `CAMERA_MOVES` | Kamera videonun yüzde 25'inden uzun bir sürede döner, yakınlaşır ya da sahne kesilir | İki televizyon maçında bu pay yüzde 80 ve yüzde 74 çıktı. Sabit kameralı maçın kopyalarında en çok yüzde 12 çıktı (`knock20`). |
| `PICTURE_TOO_GRAINY` | Gren ya da kayan ışık şeritleri 2 gri düzeyi aşar | Geliştirici ilk iki setin görüntüsüne artan miktarda gren ekledi. Yalnız görüntüyle bulunan ralli sayısı gren 1,23 iken 60, 1,75 iken 42, 2,44 iken 23 oldu (88 ralli). Görüntü ve ses aynı kopyalarda 80, 70 ve 49 ralli buldu. Sesli bir videoda bu sınır da gereğinden sıkı olabilir. |
| `NO_ROOM_ABOVE_PLAYERS` | Oyuncuların üstündeki boş pay yüzde 25'in altında kalır | Geliştirici ilk iki setin karesini üstten kırptı. Boş pay yüzde 30 iken yalnız görüntü 67, yüzde 21 iken 37 ralli buldu. Görüntü ve ses ikinci kopyada 74 ralli bulurdu, yani bu sınır sesli bir videoda gereğinden sıkı olabilir. |

Bulucu iki saniyede kısa kenarın yüzde 4'ünden uzun bir kaymayı ve iki kare arasında hem 8 gri düzeyi hem grenin iki katını aşan bir uyumsuzluğu kamera hareketi sayar. Raporladığı nedenlerin sınırları da aynı dosyalardan gelir:

| Kod | Sınır | Dosyalardaki değer |
|---|---|---|
| `CAMERA_SWAYS` | İki saniyedeki olağan kayma kısa kenarın yüzde 0,3'ünü aşar | değişmeyen kopya 0,02, `roll` 0,15, `sway1px` 0,17, `sway` 0,42 |
| `CAMERA_WAS_MOVED` | Salon karede yana ya da aşağı kısa kenarın yüzde 5,6'sından çok kayar ve orada kalır | `tripod` 44, `tripod_mid` 14, `tripod_small` 5, öbür kopyalarda en çok 2 (yüzde) |
| `GRAINY_PICTURE` | Gren 0,8 gri düzeyi aşar | değişmeyen kopya 0,34, `grain` 0,46, `more_grain` 1,23, yüzde 1 şerit 1,60 |
| `FEW_PICTURES` | Her n'inci kare saniyede 10,6 kareden az bırakır | `vfr_half` 9,4, değişmeyen kopya 12,5 |
| `PART_WITHOUT_SOUND` | Kaydın yüzde 5'inden çoğunda ses yok | geliştirici bu sınırı bir ölçüme dayanmadan seçti |
| `NO_WHISTLE` | Sesli bölümün yarısından çoğunda düdük duyulmaz | geliştirici bu sınırı bir ölçüme dayanmadan seçti |

## Televizyon maçlarında aynı bulucu

Geliştirici deneysel bulucuyu `measurements/tv_2009_2010/` klasöründeki iki maçta da çalıştırdı. Bulucu o çekim biçimi için yazılmadı.

Sürüm 0.3 iki videoyu da `CAMERA_MOVES` durumuyla reddetti ve hiçbir ralli önermedi. Sürüm 0.1 aynı videolarda görüntü ve sesle `OK` durumuyla bitmişti. Tablo sürüm 0.1'in bulduğu ralliyi ve parantez içinde bütün dosyadaki önerisini verir:

| Girdi | 2009 (101 referans ralli) | 2010, 3. set (40 referans ralli) |
|---|---|---|
| Görüntü ve ses | 2 (4) | 0 (3) |
| Yalnız görüntü | 0 (0) | 0 (0) |
| Yalnız ses | 1 (35) | 2 (72) |

Kullanıcı sürüm 0.3'ten yalnız sesi isterse bulucu görüntüye bakmaz ve bu videoları reddetmez.

## Çalışma süresi

İki sürüm ortak bir makinede aynı sürede çalışır. Tablo iki dakikalık parçalarda üç koşunun ortalamasını verir. Ölçüm sırasında makinede başka işler de çalıştı:

| Dosya | 0.1 | 0.3 |
|---|---|---|
| 1280x720, saniyede 25 kare, 2,3 Mbit/sn | 12 sn | 12 sn |
| 1920x1080, saniyede 30 kare, 5 Mbit/sn | 27 sn | 27 sn |
| 1920x1080, saniyede 30 kare, 17 Mbit/sn | 56 sn | 56 sn |

Sürüm 0.3 720p maçın tamamını (115 dakika) başka ağır işler çalışırken yaklaşık 12 dakikada bitirdi (görüntü ve sesle 716, yalnız görüntüyle 737 saniye) ve en çok 237 MB bellek kullandı. Sürüm 0.1 aynı maçı makine daha boşken 587 saniyede bitirmişti. Kamera sallandığında bulucu her kareyi yeniden hizalar: Sallanan 720p parça 13,8 saniye, sallanmayan 11,4 saniye sürdü (üçer koşunun ortalaması). Kimse 4K bir dosyada süreyi ölçmedi.

## Bu sayıların göstermediği

- **Başka bir salon:** Sürüm 0.1 görüntü ve sesle geliştirme setlerinde 88 rallinin 86'sını, kapalı setlerde 87 rallinin 76'sını buldu. Bu düşüş tek bir maçın içinde oldu. Başka bir salonda, kamerada ya da düdükte düşüş daha büyük olabilir.
- **Ürünün kendi videosu:** Uygulamanın kamerası bugün ses kaydetmez (ADR-0108). O videolar için yalnız görüntü satırları geçerlidir (sürüm 0.1'de 87 rallinin 60'ı, sürüm 0.3'te 66'sı) ve kimse bulucuyu ürünün kendi çektiği bir videoda denemedi.
- **Etiketin doğruluğu:** Kapalı setlerdeki 87 bitişin 26'sı tahmindir. Hiçbir insan etiketlere bakmadı.
- **Kazanan:** Bulucu yalnız ralli aralığı önerir. Kazanan önermez ve güven değeri üretmez.
- **Gerçek bir kötü çekim:** Bozulmuş kopyalar bir bilgisayarın ürettiği sallanma, gren, titreme, geçen kişi ve şerittir. Elde tutulan ya da karanlık salonda çalışan gerçek bir telefon başka bozulmalar da getirir (bulanıklık, sıkıştırma, odak kaybı). Kimse bulucuyu öyle bir kayıtta denemedi.
- **Kapı:** Sürüm 0.1'in 0,869 sayısı G2 kapısının 0,90 hedefinin altındadır. Bu ölçüm zaten kapı ölçümü sayılmaz.

Sıradaki anlamlı ölçüm başka bir salonda çekilmiş ikinci bir maçtır. Geliştirici o maçta sürüm 0.3'ü hiçbir ayarı değiştirmeden bir kez çalıştırır ve sonucu sürüm 0.1'in sonucuyla karşılaştırır.
