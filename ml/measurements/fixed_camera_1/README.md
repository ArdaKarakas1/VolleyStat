# Sabit kameralı bir maçta ilk ölçüm

Bu klasör, arka çizginin arkasında sabit duran bir kamerayla çekilmiş bir maçın ralli etiketlerini ve set skorlarını tutar. Geliştirici bu maçta iki ralli bulucuyu ölçtü. Birincisi paketin varsayılan bulucusudur (`motion-baseline` 0.2, `segment` komutu). İkincisi bu kamera türü için yazdığı deneysel bulucudur (`ball-in-the-air` 0.1, `segment-fixed-camera` komutu). Ölçüm 23 ve 24 Aralık 2026 tarihlidir.

Varsayılan bulucu bu maçta hiçbir ralli önermedi. Deneysel bulucu görüntü ve sesle iki kapalı setteki 87 rallinin 76'sını buldu ve 88 öneri verdi. Geliştirici bulucunun ayarlarını seçerken o iki seti kullanmadı.

Buradaki her sayının beş sınırı vardır:

- Sayılar tek bir maçtan gelir. Salon, kamera, hakem ve takımlar dört sette de aynıdır. Sayılar başka bir salondaki maç hakkında bilgi vermez.
- Kamera yüksekte ve uzakta durur ve neredeyse hiç kıpırdamaz. Oyuncuların üstünde karenin yarısından çoğu boş kalır. Alçak bir ayaktaki telefon başka bir görüntü verir ve kimse bulucuyu öyle bir videoda ölçmedi.
- Etiketleri, ikinci okumayı ve sonucun denetimini yapay zekâ yaptı. Hiçbir insan bu etiketleri doğrulamadı.
- 3. ve 4. set yalnız bir kez temiz test oldu. O testten sonra seçilen ya da değişen hiçbir şeyin temiz sayısı yoktur. Yeni bir temiz sayı ikinci bir maç ister.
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

175 başlangıcın hepsi `SURE` durumundadır. 96 bitiş de `SURE` taşır. Kalan 79 bitişte bir oyuncu, file ya da kadraj topun yere değdiği anı gizler. Dosya bu bitişlere `ESTIMATE` ve bir `endIntervalMs` aralığı yazar. Aralıkların medyan genişliği 0,5 saniye, en genişi 2,4 saniyedir. Tahmin sayısı setlere göre sırayla 22, 31, 16 ve 10'dur. `measurements/tv_2009_2010/README.md` bu alanların anlamını tablo olarak verir.

## Set skorları

Skorlar salonun duvarındaki tabeladan gelir ve yapay zekâ onları videodan okudu: 25-18, 19-25, 25-15, 22-25. Kimse bu skorları yayımlanmış bir sonuçla karşılaştırmadı. Her setteki ralli ve kazanan sayısı bu skora eşittir (1. setteki tekrar dışında). Okuma kazananların çoğunu aynı tabeladan yazdı, bu yüzden bu eşitlik etiketin bağımsız bir kanıtı olmaz.

Dosya setler 2-2 iken, beşinci setten önce biter. Depo bu yüzden maçın sonucunu yazmaz. `check-result` komutu kimsenin kazanmadığı bir maçı reddeder. Bu klasör her sete kendi dosyasını verir ve o dosyada seti tek setlik bir maç olarak anlatır (`setsToWin: 1`). Komut bu dört dosyada seti "set 1" diye yazar.

## Geliştirme setleri ve kapalı setler

Geliştirici deneysel bulucunun kurallarını ve ayarlarını yalnız 1. ve 2. setle (88 ralli) seçti. 3. ve 4. set (87 ralli) kapalı kaldı. Geliştirici kodu ve ayarları 23 Aralık'ta dondurdu, kapalı setlerin etiket dosyalarını ancak o andan sonra açtı ve dondurulmuş sürümü onlarla bir kez karşılaştırdı. Geliştirici dondurmadan önce kapalı setlerin ralli sayısını ve üç rallinin bitiş anını biliyordu.

Aşağıdaki bozulmuş kopyalar aynı iki seti yeniden kullanır. Geliştirici o sonuçlara bakarak sürüm 0.1'de hiçbir şeyi değiştirmedi.

Bulucu kapalı setlerde de bütün dosyanın düzeylerini okur: salonun ses düzeyini ve oyuncuların karede durduğu yeri. Bu bilgi etiket içermez. Canlı bir yayında o bilgi yoktur.

Paketteki kod dondurulmuş kodun yeniden yazılmış hâlidir. Geliştirici paketin komutunu videonun tamamında üç girdiyle çalıştırdı. Komut dondurulmuş kodun önerilerini üçünde de milisaniyesine kadar aynı verdi (176, 177 ve 179 öneri).

## Ölçümü yeniden yapma

Önce depo kökünde `pip install -e ml` komutunu çalıştırın. Öbür komutlar `ml/` klasöründen çalışır ve `ffmpeg` ister. Geliştirici ölçümü ffmpeg 6.1.1 ile yaptı. Başka bir sürüm kareleri farklı çözebilir ve birkaç öneriyi değiştirebilir.

`D` videonun ve tahminlerin duracağı klasördür ve deponun dışında kalır. `md5sum` çıktısı yukarıdaki özetle aynı olmalıdır. Görüntüyü okuyan her koşu dört çekirdekli ortak bir makinede yaklaşık 10 dakika, yalnız ses koşusu 1 dakika sürdü.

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

`evaluate` komutu bütün dosyayı karşılaştırır ve geliştirme setlerini de sayar. Bu yüzden onun toplamı (görüntü ve sesle 175 rallinin 162'si) bir test sonucu değildir. Set başına sayıları aşağıdaki kod verir. Kod bir öneriyi, orta noktası setin ilk servisi ile son topu arasındaysa o sete sayar:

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

| Bulucu | Girdi | Kapalı setler (87 ralli): bulunan | Setlerin içindeki öneri | F1 | Geliştirme setleri (88 ralli): bulunan / öneri |
|---|---|---|---|---|---|
| `ball-in-the-air` 0.1 | görüntü ve ses | 76 | 88 | 0,869 | 86 / 88 |
| `ball-in-the-air` 0.1 | yalnız görüntü | 60 | 83 | 0,706 | 67 / 85 |
| `ball-in-the-air` 0.1 | yalnız ses | 48 | 88 | 0,549 | 63 / 91 |
| `motion-baseline` 0.2 | görüntü | 0 | 0 | yok, bulucu öneri vermedi | 0 / 0 |

Geliştirme setlerinin sayısı bir test sonucu değildir, çünkü geliştirici ayarları o setlere bakarak seçti.

`motion-baseline` `NO_SEPARATION` durumuyla bitti: Hareketli düzeyin durgun düzeye oranı 1,66 çıktı ve bulucu en az 3,0 ister. Geliştirici bu sınırı kaldırınca (`--min-contrast-ratio 1.01`) bulucu kapalı setlerde 101 öneri verdi ve hiçbir ralliyi bulmadı. Geliştirici bulucunun bütün parametrelerini 1. ve 2. sete ayarlayınca bulucu kapalı setlerde 104 öneriyle 12 ralli buldu. O ayar şudur: `--smooth-window-ms 2000 --min-contrast-ratio 1.01 --enter-level 1.0 --exit-level 0.9 --merge-gap-ms 3000 --min-rally-ms 4000`.

Deneysel bulucunun kapalı setlerdeki ayrıntıları:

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

`check-result` komutunun saydığı öneriler:

| Set | Tabeladaki sayı | Görüntü ve ses | Yalnız görüntü | Yalnız ses |
|---|---|---|---|---|
| 1 (bir ralli tekrar oynandı) | 43 | 44 | 42 | 44 |
| 2 | 44 | 44 | 43 | 47 |
| 3 | 40 | 41 | 38 | 41 |
| 4 | 47 | 47 | 45 | 47 |

Yalnız ses kullanan koşu 4. sette 47 sayıya karşı 47 öneri verdi ve 47 rallinin yalnız 24'ünü buldu. Eşit bir adet sınırların doğru olduğunu göstermez.

## Aynı maçın bozulmuş kopyaları

Geliştirici kapalı setleri taşıyan bölümü dört biçimde, sesi bir biçimde bozdu ve bulucuyu her kopyada yeniden çalıştırdı. Bütün kopyalar tek bir kayıttan gelir. Kopyalar bulucuyu neyin bozduğunu gösterir. Bulucunun başka bir videoda kaç ralli bulacağını göstermez.

Tablo kapalı setlerdeki 87 ralliyi sayar. Öneri sayısı setlerin arasındaki önerileri de içerir. Parantezdeki sayı hiçbir ralliye dokunmayan öneridir.

| Kopya | Görüntü ve ses: bulunan / öneri | Yalnız görüntü: bulunan / öneri |
|---|---|---|
| Değişmeyen kopya (`same`) | 76 / 88 (1) | 61 / 91 (11) |
| Kamera sürekli 1280 pikselde en çok 2,5 piksel sallanır (`sway`) | 43 / 61 (0) | 6 / 23 (5) |
| Parlaklık yarıya iner, görüntü grenlenir (`grain`) | 48 / 94 (9) | 20 / 85 (12) |
| Parlaklık yarıya iner, gren çok artar (`more_grain`) | 42 / 67 (4) | 0 / 12 (8) |
| Parlaklık üç saniyede bir yüzde 3 artıp azalır (`flicker`) | 62 / 96 (9) | 45 / 92 (12) |
| Ses kaydı var ve bütünüyle sessiz (`silent`) | 54 / 72 (1) | ses kullanılmaz |

Değişmeyen kopya yalnız ikinci yarıyı taşır. Bulucu düzeyleri bu yüzden daha kısa bir dosyadan okur ve yalnız görüntüyle 60 yerine 61 ralli bulur.

Sürüm 0.1 bu durumların hiçbirini fark etmez ve hepsinde `OK` durumuyla biter. Sessiz ses kaydında bulucu yalnız görüntüyle çalıştığından daha az ralli bulur, çünkü bulucu düdüğün yokluğunu bir öneriye karşı sayar. Çıktıdaki `evidence.whistles` alanı o kopyada 0 yazar.

Kopyaları ve sayıları aşağıdaki komutlar üretir. Beş kayıpsız dosya yaklaşık 7 GB yer tutar ve `ffmpeg` onları ortak bir makinede yaklaşık 16 dakikada yazdı.

```bash
S="scale=320:180:flags=area,format=gray"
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

Sessiz kopya dosyanın tamamını kapsar. Onun sayılarını "Ölçümü yeniden yapma" bölümündeki kod verir (`FIXED1.silent.json`).

Geliştirici dondurulmuş kodla başka kopyalar da denedi. Bulucu 1920x1080, 640x360, saniyede 30 kareye çevrilmiş, aynalanmış, 3 derece eğilmiş ve yüzde 80'ine kırpılmış kopyalarda görüntü ve sesle 75 ile 77 arasında ralli buldu. Bu belge o kopyaların komutlarını vermez.

## Televizyon maçlarında aynı bulucu

Geliştirici dondurulmuş bulucuyu `measurements/tv_2009_2010/` klasöründeki iki maçta da çalıştırdı. Bulucu o çekim biçimi için yazılmadı. Tablo bulunan ralliyi ve parantez içinde bütün dosyadaki öneriyi verir.

| Girdi | 2009 (101 referans ralli) | 2010, 3. set (40 referans ralli) |
|---|---|---|
| Görüntü ve ses | 2 (4) | 0 (3) |
| Yalnız görüntü | 0 (0) | 0 (0) |
| Yalnız ses | 1 (35) | 2 (72) |

Bulucu görüntü ve sesle bu iki videoda da `OK` durumuyla bitti. `OK` durumu bu yüzden videonun bulucuya uygun olduğunu göstermez.

## Bu sayıların göstermediği

- **Başka bir salon:** Bulucu geliştirme setlerinde 88 rallinin 86'sını, kapalı setlerde 87 rallinin 76'sını buldu. Bu düşüş tek bir maçın içinde oldu. Başka bir salonda, kamerada ya da düdükte düşüş daha büyük olabilir.
- **Ürünün kendi videosu:** Uygulamanın kamerası bugün ses kaydetmez (ADR-0108). O videolar için yalnız görüntü satırı geçerlidir (87 rallinin 60'ı) ve kimse bulucuyu ürünün kendi çektiği bir videoda denemedi.
- **Etiketin doğruluğu:** Kapalı setlerdeki 87 bitişin 26'sı tahmindir. Hiçbir insan etiketlere bakmadı.
- **Kazanan:** Bulucu yalnız ralli aralığı önerir. Kazanan önermez ve güven değeri üretmez.
- **Kapı:** 0,869 sayısı G2 kapısının 0,90 hedefinin altındadır. Bu ölçüm zaten kapı ölçümü sayılmaz.

Sıradaki anlamlı ölçüm başka bir salonda çekilmiş ikinci bir maçtır. Geliştirici o maçta sürüm 0.1'i hiçbir ayarı değiştirmeden bir kez çalıştırır.
