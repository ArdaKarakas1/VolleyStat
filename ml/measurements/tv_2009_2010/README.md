# İki televizyon maçında ilk ölçüm

Bu klasör `motion-baseline` 0.2 sürümünün gerçek maçtaki ilk ölçümünü yeniden yapmak için gereken etiketleri ve resmi sonuçları tutar. Ölçüm 23 Aralık 2026 tarihlidir.

Buradaki her sayı şu sınırlarla okunur:

- İki video eski televizyon yayınıdır. Kamera salonun yan tarafında durur ve oyunu dönerek izler. Yayın sahneyi keser ve rallileri tekrar gösterir.
- Etiketleri, ikinci okumayı ve sonucun denetimini yapay zekâ yaptı. Hiçbir insan bu etiketleri doğrulamadı.
- Ürün, arka çizginin arkasında sabit duran bir telefonun videosunu işleyecek. Buradaki sayılar o çekim hakkında bilgi vermez.
- G0–G8 kapıları `NOT_MEASURED` kalır, çünkü plan kilitli bir test kümesi, iki anotatör ve ürünün çekim biçiminde video ister (`docs/AI_PLAN.md`).

## Dosyalar

| Dosya | İçerik |
|---|---|
| `M2009.labels.json` | 2009 finalinin videoda kalan 101 rallisi: 1. sette 37, 2. sette 46, 3. sette 18 |
| `M2010_set3.labels.json` | 2010 finalinin 3. setindeki 40 ralli |
| `M2009.official.json`, `M2010.official.json` | İki maçın resmi sonucu, `check-result` komutunun okuduğu biçimde |

`HOME` iki maçta da Baruch takımıdır. `AWAY` 2009'da CCNY, 2010'da Hunter takımıdır.

## Videolar

Depo videoları içermez. Aşağıdaki adresler ve özetler dosyaları tanıtır.

| Kimlik | archive.org öğesi | Dosya | Süre | md5 |
|---|---|---|---|---|
| `M2009` | [Marcelobronxnet-CUNYWomenVolleyballChampionship2009BaruchVsCCNY666](https://archive.org/details/Marcelobronxnet-CUNYWomenVolleyballChampionship2009BaruchVsCCNY666) | `.wmv`, 580.849.374 bayt | 4652 sn | `1bd8e566b98022ce5d2670f188165cf1` |
| `M2010` | [Marcelobronxnet-CUNYAC2010WomensVolleyballChampionshipBronxNetSports201](https://archive.org/details/Marcelobronxnet-CUNYAC2010WomensVolleyballChampionshipBronxNetSports201) | `.mp4`, 710.945.934 bayt | 6335 sn | `648313fde15bc8cc288f04b6a28d0c68` |

İki video bir ABD üniversite konferansının (CUNYAC) kadınlar finalidir. BronxNet televizyonu maçları yayımladı ve videoları archive.org'a yükledi. Yükleyici iki öğeye de Creative Commons'ın kamu malı (public domain) işaretini koydu. Bu işaret yükleyicinin kendi beyanıdır ve kimse beyanın doğruluğunu denetlemedi. İşaret, görüntüdeki kişilerin izni hakkında da bir şey söylemez. Depo bu yüzden yalnız adresleri ve özetleri taşır.

## Etiketler nasıl oluştu

Yapay zekâ videoların karelerini okudu, düdüğü seste aradı ve her ralli için dört değer yazdı: başlangıç, bitiş, servis atan taraf ve kazanan taraf. Okuma tek geçişte bitti. Başlangıç servis temasıdır. Bitiş topun oyundan çıktığı andır: Top yere değer ya da hakem oyunu durdurur.

İkinci bir yapay zekâ okuması 40 ralliyi (dört setin her birinden 10) ilk etiketleri görmeden yeniden etiketledi. İki okuma 40 rallinin hepsinde aynı kazananı ve aynı servis tarafını yazdı. İki okumanın farkının medyanı başlangıçta 40 ms, bitişte 75 ms çıktı. Yalnız bir rallide fark 1 saniyeyi aştı: Bir tekrar görüntüsü o rallinin servisini gizler. Bu uyum iki insanın uyumunu göstermez, çünkü iki okuma da aynı yanlışa düşebilir. Klasör ikinci okumanın dosyasını içermez.

Bu depo bu etiketlere **referans etiket** der. Paket "gold" sözcüğünü insanların doğruladığı etiket için kullanır. `evaluate` komutunun `--gold` seçeneği yalnız dosyanın karşılaştırmadaki yerini söyler. Dosyalar bu durumu iki yerde taşır:

- Her ralli `reviewStatus: "UNREVIEWED"` değerini taşır, çünkü hiçbir insan etikete bakmadı.
- Dosyalar `groundTruthStatus` alanını taşımaz, çünkü o alanın her değeri bir insan etiketçiyi ya da hakemi anlatır.

### Belirsiz sınırlar

`startBoundaryStatus` ve `endBoundaryStatus` alanları her sınırın ne kadar bilindiğini söyler:

| Değer | Anlam |
|---|---|
| `SURE` | Görüntü ya da düdük sınırı yaklaşık 0,3 saniye içinde belirler. |
| `OUTER_LIMIT` | Görüntü sınırı göstermez. Dosya olabilecek en erken başlangıcı ya da en geç bitişi yazar. En geç bitiş çoğu zaman düdüktür. |
| `ESTIMATE` | Görüntü sınırı göstermez. Dosya aralığın içinden bir tahmin yazar. |

`SURE` olmayan her sınırın yanında `startIntervalMs` ya da `endIntervalMs` alanı durur. Gerçek sınır bu aralıktadır. `notes` alanı nedeni İngilizce olarak yazar. İki sınırı da `SURE` olan ralli sayısı 2009'da 101'in 75'i, 2010'da 40'ın 25'idir. Bir ralliyi (`M2009-S2-P15`) kamera hiç göstermez. Okuma o sayıyı skor grafiğinden çıkardı ve ralliye `INFERRED` yazdı.

2009 videosunda 3. setin 10. sayıdan 34. sayıya kadar olan 25 sayısı yoktur. Bu 25 sayı eksik malzemedir ve buradaki hiçbir komut onları kaçan ralli saymaz. `sequence` alanı rallinin setteki sayı sırasıdır, bu yüzden o sette 9'dan 35'e atlar.

## Resmi sonuçlar

2009 skoru videonun 3998. saniyede gösterdiği tablodan gelir: 12-25, 21-25, 18-25. 2010 skoru Hunter takımının maç programı sayfasından gelir: 25-15, 14-25, 15-25, 18-25. Eksiksiz üç sette (2009'un 1. ve 2. seti, 2010'un 3. seti) etiketlerin ralli ve kazanan sayısı bu skorlara eşittir.

Kaynaklar sayıların sırasını yayımlamaz, bu yüzden `points` alanı `null` kalır. Setlerin video içindeki aralıklarını da aynı yapay zekâ okuması yazdı. 2009 dosyası maçın tamamını içermediğini söyler ve 3. sete aralık vermez. Okuma 2010'un 1., 2. ve 4. setindeki rallileri saymadı. Bu üç sette videonun bir sayıyı atlayıp atlamadığını kimse denetlemedi.

## Ölçümü yeniden yapma

Aşağıdaki komutlar `ml/` klasöründen çalışır. `D` videoların ve tahminlerin duracağı klasördür ve deponun dışında kalır.

```bash
D=/tmp/tv; mkdir -p "$D"
A=Marcelobronxnet-CUNYWomenVolleyballChampionship2009BaruchVsCCNY666
B=Marcelobronxnet-CUNYAC2010WomensVolleyballChampionshipBronxNetSports201
curl -L -o "$D/M2009.wmv" "https://archive.org/download/$A/$A.wmv"
curl -L -o "$D/M2010.mp4" "https://archive.org/download/$B/$B.mp4"
md5sum "$D/M2009.wmv" "$D/M2010.mp4"

python -m volleystat_ml segment "$D/M2009.wmv" --video-id M2009 --out "$D/M2009.pred.json"
python -m volleystat_ml segment "$D/M2010.mp4" --video-id M2010 --out "$D/M2010.pred.json"

T=measurements/tv_2009_2010
python -m volleystat_ml validate-labels "$T/M2009.labels.json"
python -m volleystat_ml validate-labels "$T/M2010_set3.labels.json"
python -m volleystat_ml evaluate --gold "$T/M2009.labels.json" --pred "$D/M2009.pred.json"
python -m volleystat_ml evaluate --gold "$T/M2010_set3.labels.json" --pred "$D/M2010.pred.json"
python -m volleystat_ml check-result --result "$T/M2009.official.json" --pred "$D/M2009.pred.json"
python -m volleystat_ml check-result --result "$T/M2010.official.json" --pred "$D/M2010.pred.json"
```

`evaluate` komutu bütün dosyayı karşılaştırır. Komut 2009'da 159 öneriden 4'ünü 101 ralliden 4'üyle eşler (precision 0,025, recall 0,040, F1 0,031). 2010'da 275 öneriden 2'si 40 ralliden 2'siyle eşleşir. 2010 etiketi yalnız 3. seti kapsar, bu yüzden o dosyanın precision ve F1 değeri bir şey anlatmaz.

Komut tek bir seti seçemez. Set başına sayıları aşağıdaki kod verir. Kod bir öneriyi, setin ilk servisi ile son topu arasındaki zamana dokunuyorsa o sete sayar:

```bash
python - "$D" <<'EOF'
import json, sys
from volleystat_ml.metrics import evaluate_boundaries

for labels, video in (("M2009", "M2009"), ("M2010_set3", "M2010")):
    rallies = json.load(open(f"measurements/tv_2009_2010/{labels}.labels.json"))["rallies"]
    proposals = [(p["startMs"], p["endMs"]) for p in json.load(open(f"{sys.argv[1]}/{video}.pred.json"))["rallies"]]
    for number in sorted({rally["setNumber"] for rally in rallies}):
        labelled = [(r["startMs"], r["endMs"]) for r in rallies if r["setNumber"] == number]
        inside = [p for p in proposals if p[0] <= labelled[-1][1] and p[1] >= labelled[0][0]]
        touched = [[r for r in labelled if p[0] < r[1] and p[1] > r[0]] for p in inside]
        single = [(p, t[0]) for p, t in zip(inside, touched) if len(t) == 1]
        print(video, "set", number, "| labels", len(labelled), "| proposals", len(inside),
              "| found", evaluate_boundaries(labelled, inside, 1000).tp,
              "| rallies no proposal touches", sum(not any(r in t for t in touched) for r in labelled),
              "| touch several rallies", sum(len(t) > 1 for t in touched), "| touch none", sum(not t for t in touched),
              "| touch one", len(single), "of which start > 1 s early", sum(p[0] < r[0] - 1000 for p, r in single),
              "and end > 1 s late", sum(p[1] > r[1] + 1000 for p, r in single))
EOF
```

## Sonuç

Bir ralli, önerinin başlangıcı ve bitişi ayrı ayrı 1000 ms içinde kalırsa bulunmuş sayılır.

| Set | Referans ralli | Öneri | Bulunan | Birden çok ralliye dokunan öneri | Hiçbir ralliye dokunmayan öneri |
|---|---|---|---|---|---|
| 2009, 1. set | 37 | 32 | 1 | 6 | 5 |
| 2009, 2. set | 46 | 42 | 3 | 13 | 11 |
| 2009, 3. set (dosyada kalan bölüm) | 18 | 17 | 0 | 4 | 5 |
| 2010, 3. set | 40 | 45 | 2 | 7 | 13 |
| Toplam | 141 | 136 | 6 | 30 | 34 |

Her referans ralliye en az bir öneri dokunur, yani baseline hiçbir ralliyi tamamen atlamadı. Hata sınırlarda ve fazla önerilerdedir. 136 önerinin 72'si tek bir ralliye dokunur. Bu 72 önerinin 46'sı ralliden 1 saniyeden çok önce başlar ve 50'si ralliden 1 saniyeden çok sonra biter. 30 öneri art arda gelen rallileri birleştirir. 34 öneri oyunun durduğu anlarda çıkar.

Dosyada 2009'un 3. setinden yalnız 18 ralli kalır. Bu sayı 30'un altındadır, bu yüzden tablo yalnız ham sayı verir. Toplamdaki 141 ralli de tek bir yayıncının iki maçından gelir ve ürünün maçlarını temsil etmez.

`check-result` komutu 2009'da 1. set için 37 sayıya karşı 32, 2. set için 46 sayıya karşı 41 öneri sayar. Komut 2010'da setler için sırayla 40 sayıya karşı 58, 39'a karşı 41, 40'a karşı 44 ve 43'e karşı 65 öneri sayar. Komut bir öneriyi orta noktasına göre bir sete koyar, bu yüzden 41 ve 44 sayıları yukarıdaki tablodan bir eksiktir. 2009'da 86 öneri karşılaştırmanın dışında kalır. Bu 86 öneri 3. setin önerilerini de içerir. 2010'da 67 öneri setlerin dışında kalır.

Üç sette öneri sayısı resmi sayıya yakındır: 32'ye karşı 37, 41'e karşı 46, 44'e karşı 40. Aynı setlerde baseline sırayla yalnız 1, 3 ve 2 ralliyi buldu. Yakın bir adet, bir analizin iyi olduğunu göstermez.
