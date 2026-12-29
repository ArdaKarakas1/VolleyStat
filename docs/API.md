# Yerel geliştirme API'si (v0.14)

**Kök:** `http://127.0.0.1:8000/v1`. Android emülatöründen `http://10.0.2.2:8000/v1`.
**Kapsam:** Yalnızca yerel geliştirme. TLS yoktur. Sağlık, kayıt, giriş ve davet okuma (`POST /links/resolve`) dışındaki her uç oturum ister ve sunucu her maçı yalnız sahibi olan hesaba gösterir.

Makinece okunur sözleşme: [openapi-local-dev.json](openapi-local-dev.json). Dosya `create_app().openapi()` çıktısıdır.

Sürüm 0.4 analiz işlerini, rallileri, inceleme kartlarını, kanıt videosunu ve maç raporunu ekler. Bu uçların sözleşmesi [API_V1.md](API_V1.md) belgesindedir. Bu belge maç, yükleme ve video uçlarını anlatır.

Sürüm 0.4.1 `PUT /matches/{id}` ve `DELETE /matches/{id}` uçlarını ekler. Daha eski bir sunucu bu iki çağrıya `405 METHOD_NOT_ALLOWED` döner. Android uygulamasının 0.4.2 sürümü bu iki ucu kullanır ve bu yüzden sunucunun 0.4.1 sürümünü ister.

Sürüm 0.5.0 ralli düzeltme uçlarını ve liste onayını ekler ([API_V1.md](API_V1.md), bölüm 9). Ralli listesi yanıtı o sürümün set skorlarını, rapor da kullanıcının düzeltme sayısını taşır. Android uygulamasının 0.5.0 sürümü bu uçları kullanır ve bu yüzden sunucunun 0.5.0 sürümünü ister.

Sürüm 0.6.0 maç kuralını ekler (`rules` alanı ve `PUT /matches/{id}/rules`, [API_V1.md](API_V1.md) bölüm 1). Android uygulamasının 0.6.0 sürümü sunucunun 0.6.0 sürümünü ister. Daha eski bir sunucu `rules` alanını yok sayar ve maçı FIVB kuralıyla sayar. Uygulama o sunucunun ralli listesini okuyamaz ve bunu ralli listesi ekranında söyler.

Sürüm 0.7.0 bir videoyu maçlara böler ([API_V1.md](API_V1.md) bölüm 7, ADR-0118). Rapor `score.sets` ve `score.setsWon` yerine `score.matches` ve `score.unplacedRallies` taşır. Ralli listesi `sets` yerine `matches` taşır ve her `scoreAfter` rallinin maç numarasını da taşır. Android uygulamasının 0.7.0 sürümü sunucunun 0.7.0 sürümünü ister. Uygulama daha eski bir sunucunun ralli listesini ve raporunu okuyamaz, çünkü o sunucu bu alanları göndermez. Uygulama bu durumda ralli listesi ve rapor ekranında sunucunun güncel sürümle çalışıp çalışmadığını denetlemeyi söyler.

Sürüm 0.8.0 hesapları ekler ([API_V1.md](API_V1.md) bölüm 10, ADR-0119): kayıt, giriş, çıkış, görünen ad, şifre değişikliği ve hesap silme. Oturum isteyen uçlar `Authorization: Bearer <oturum anahtarı>` başlığını ister. Başlık yoksa ya da oturum bittiyse sunucu `401 AUTH_REQUIRED` ve `WWW-Authenticate: Bearer` döner. Bu sürümde yalnız `/auth/logout` ve `/me` uçları oturum ister. Maç, yükleme, analiz ve rapor uçları oturumsuz çalışmayı sürdürür, bu yüzden uygulamanın 0.7.0 sürümü 0.8.0 sunucusuyla çalışır. `GET /health` yanıtı `accounts` alanını da taşır. Bu alanın `signup` değeri kayıt kapısını bildirir: `LINK` ya da `OPEN`.

Sürüm 0.9.0 erişimi ve depolama sınırlarını ekler ([API_V1.md](API_V1.md) bölüm 10, ADR-0119). Bu sürümde `GET /health`, `POST /auth/register` ve `POST /auth/login` dışındaki her uç oturum istiyordu. Sürüm 0.11.0 oturum istemeyen uçlara `POST /links/resolve` ucunu ekler. Bir hesabın açtığı maç o hesabın kişisel maçıdır ve sunucu maçı, yüklemelerini, videolarını, analizlerini ve raporunu yalnız o hesaba gösterir. Başka bir hesap `403 NOT_A_MEMBER` alır. Sunucu 0.9 öncesi sürümlerin sakladığı maçları hiçbir hesaba bağlamaz (`LEGACY`). Operatör bu maçları `python -m app.admin legacy` komutuyla bir hesaba bağlar ya da siler. Sunucu kayıt koduyla açılan bir hesabın kişisel videolarına 8 GiB, kodsuz açılan bir hesabınkine 4 GiB ve bütün hesaplarınkine 40 GiB ayırır. Sunucu diskteki boş yeri 20 GiB'ın altına indirecek bir yüklemeyi reddeder ve bu denetimde bitmemiş yüklemelerin henüz gelmeyen baytlarını da sayar. Sunucu açık kaldığı toplam bir gün boyunca parça almayan yarım yüklemeyi kapatır ve baytlarını siler. Sunucu hesabı silerken hesaba ait maçları da siler. Uygulamanın 0.9.0 sürümü sunucunun 0.9.0 sürümünü ister, çünkü uygulamanın hesap silme ve gizlilik metinleri yalnız bu sunucu için doğrudur. Uygulama 0.9 kota ve disk retlerini sunucunun gönderdiği sayılarla yazar ve sunucunun göstermediği bir maçı silinmiş saymaz. Uygulamanın 0.8.0 sürümü her isteğe oturumunu ekler, ama ekip onu 0.9.0 sunucusuyla kullanmayı önermez. Uygulama 0.8'in hesap silme ekranı sunucunun maç listesindeki maçları hesapla birlikte silmeyeceğini yazar. Sunucu 0.9 ise uygulama 0.8'in bu sunucuya yüklediği maçları hesapla birlikte siler. Uygulama 0.8 analiz işini sorunca aldığı `403 NOT_A_MEMBER` yanıtını bir bağlantı hatası sayar. Uygulama bu durumda sunucudan iş durumunu alamadığını yazar ve ekran açık kaldıkça işi beş saniyede bir yeniden sorar. Uygulamanın 0.7.0 sürümü oturum göndermez ve 0.9.0 sunucusuyla artık çalışmaz. Sunucu `/docs`, `/redoc` ve `/openapi.json` adreslerini sunmaz. Makinece okunur sözleşme yalnız depodaki dosyadadır.

Sürüm 0.10.0 kodsuz kaydı varsayılan yapar ([API_V1.md](API_V1.md) bölüm 10). Operatör `VOLLEYSTAT_SIGNUP` ayarını vermezse sunucu bağlantı ve kod olmadan yapılan kaydı kabul eder ve `GET /health` yanıtında `accounts.signup` değerine `OPEN` yazar. Operatör bu kaydı `VOLLEYSTAT_SIGNUP=link` ayarıyla kapatabilir. O zaman sunucu bağlantı ve kod taşımayan bir kayıt isteğine `403 SIGNUP_CLOSED` döner ve `details.reason` alanına `NO_LINK` yazar. Ayar `open` ya da `link` değerini alır. Sunucu boş değer dahil başka bir değerle başlamaz. Sunucu 0.9.0'daki gibi kodsuz açılan hesabın kişisel videolarına 4 GiB, kayıt koduyla açılan hesabınkine 8 GiB ayırır. Sunucu 0.8.0 ve 0.9.0 `accounts.teams` alanını da gönderiyordu. Sürüm 0.10.0 bu alanı ve `VOLLEYSTAT_TEAMS` ayarını kaldırır. Ortamda bu ayar kalırsa sunucu günlüğe bir uyarı yazar ve yine başlar. Sürüm 0.10.0 takımları da ekler ([API_V1.md](API_V1.md) bölüm 10, Takımlar). Oturum açmış her hesap `PUT /teams/{id}` ile bir takım kurar ve takımın kaptanı olur. Bir takımın her zaman 6 as yeri ve 0 ile 6 arasında yedek yeri vardır. Kaptan takımın adını ve maç gününü `PUT /teams/{id}/settings` ile, yedek yeri sayısını ve üyelerin yerini `PUT /teams/{id}/seats` ile değiştirir. Sunucu `GET /teams` ve `GET /teams/{id}` yanıtlarında bir takımı yalnız üyelerine gösterir. `GET /me` yanıtındaki `teams` listesi hesabın takımlarını taşır. Bir hesap en çok 20 takımın üyesi ve en çok 3 takımın kaptanı olabilir. Hesap bir günde en çok 3 takım kurabilir. Üye kendi forma numarasını `PUT /teams/{id}/members/{userId}/jersey` ile yazar ve takımdan `DELETE /teams/{id}/members/{userId}` ile ayrılır. Kaptan bir üyeyi aynı uçla çıkarır ve sunucu çıkarılan hesabı takımda engeller. Kaptan engelleri `GET /teams/{id}/blocks` ile görür ve `DELETE /teams/{id}/blocks/{userId}` ile kaldırır. Kaptan yeni üyeleri gördüğü anı `POST /teams/{id}/joins-seen` ile bildirir. Kaptan kaptanlığı `POST /teams/{id}/captain` ile devreder ve takımı `DELETE /teams/{id}` ile siler. Kaptan takımın logosunu `PUT /teams/{id}/logo` ile yükler ve `DELETE /teams/{id}/logo` ile siler. Takımın üyeleri logoyu `GET /teams/{id}/logo` ile okur. Sunucu logo olarak yalnız basit kayıplı WebP dosyası kabul eder. Sunucu hesabı silerken hesabın kaptanı olduğu her takımda kaptanlığı en erken katılan öteki üyeye verir. Takımda başka üye yoksa sunucu takımı siler. Sınırdaki bir hesap yeni takım için `409 TEAM_LIMIT_REACHED` alır. Sunucu bir hesabın son 24 saatteki dördüncü kurma isteğine `429 TOO_MANY_ATTEMPTS` döner ve `details.scope` alanına `TEAMS` yazar. Bu sürümde kişi başka birinin takımına katılamaz. Uygulamanın 0.10.0 sürümü takım uçları için sunucunun 0.10.0 sürümünü ister. Daha eski bir sunucu takım uçlarını tanımaz ve `404 NOT_FOUND` ya da `405 METHOD_NOT_ALLOWED` döner. Uygulama bu durumda sunucunun sürümünün uygulamadan eski olduğunu ve uygulamanın bu sunucuda takım kuramadığını yazar. Uygulama 0.10 başlangıç ve kayıt ekranlarında `accounts.signup` değerini okur. Değer `OPEN` ise kayıt formu kayıt kodu alanını Kayıt Kodum Var düğmesinin arkasında tutar.

Sürüm 0.11.0 takıma davetle katılmayı ekler ([API_V1.md](API_V1.md) bölüm 10, Katılma). Kaptan takımı kurunca sunucu takımın ilk davetini de oluşturur ve davetin anahtarını ve kodunu aynı yanıtta gönderir. Kaptan `POST /teams/{id}/invite` ile yeni bir davet oluşturur, `DELETE /teams/{id}/invite` ile daveti kapatır ve `GET /teams/{id}/invite` ile davetin durumunu okur. Bir kişi davetin hangi takıma ait olduğunu `POST /links/resolve` ile öğrenir. Sunucu bu uçta oturum istemez. Hesabı olmayan kişi davetle hesap da açar (`POST /auth/register`, `link` alanı). Kişi `POST /join-attempts` ile takımda bir yer ister. Boş yer varsa sunucu yeri 10 saniye ayırır. Boş yer yoksa ve başka biri karar veriyorsa sunucu kişiyi sıraya alır. Kişi sırasını `GET /join-attempts/{id}` ile izler, öneriyi `POST /join-attempts/{id}/ack` ile alır ve kararını `POST /join-attempts/{id}/decision` ile gönderir. Kişi `DELETE /join-attempts/{id}` ile vazgeçer. Kaptan takımın dolmasını `GET /teams/{id}/live` ile izler. Team yanıtının `invite` alanı kaptana davetin durumunu gösterir. Kaptan bir üyeyi çıkarırken `?renewInvite=true` ile daveti de yeniler. Bir kişi bir yer için karar verirken kaptanın o yeri kaldıran isteği `409 SEATS_IN_USE` alır. `GET /health` yanıtı `links` alanını da taşır. Sunucu 0.10'un depolama klasörünü açarken yalnız yeni tabloları ekler. 0.10'da kurulan bir takımın daveti yoktur ve kaptan ilk daveti kendisi oluşturur. Uygulamanın 0.10.0 sürümü bu sunucuyla çalışır ve katılma ekranı taşımaz. Ekip bu ekranları sonraki bir sürümle ekler.

Sürüm 0.12.0 analizin hata verdiği maç için bir çıkış yolu ekler ([API_V1.md](API_V1.md) bölüm 3 ve 9, ADR-0124). Kullanıcı `FAILED` işe `POST /analyses/{id}/rallies` ile ilk ralliyi ekler ve sunucu işi `NEEDS_REVIEW` durumuna geçirir. İş ve rapor analizin hatasını `failure` alanında taşır. Hata veren analizin önerdiği ralli sayısı işte ve raporda `null` gelir. İşin `canAddRallies` alanı kullanıcının ralli ekleyip ekleyemeyeceğini söyler. Uygulama kendisini `X-VolleyStat-App` başlığıyla tanıtır. Uygulamanın 0.10.2 ve daha eski sürümleri bu başlığı göndermez. Sunucu o sürümlere elle başlayan listenin işini `FAILED` durumuyla gösterir ve o listenin raporunu vermez. Bu sürümler sunucunun 0.12.0 sürümüyle çalışmayı sürdürür. Veritabanının yapısı değişmedi.

Sürüm 0.13.0 veritabanının kopyalarını ekler (ADR-0125). Bu sürümde hiçbir uç değişmedi. Android uygulamasının 0.10 sürümleri bu sunucuyla çalışır. Operatör kopyaları `VOLLEYSTAT_BACKUP_DIR` ayarıyla ve `python -m app.admin` komutunun `backup`, `restore` ve `status` işleriyle yönetir ([README](../README.md), Yerel çalıştırma).

Sürüm 0.14.0 hesabın maç listesini ekler (`GET /matches`, [API_V1.md](API_V1.md) bölüm 1, ADR-0126). Sunucu listede hesabın kişisel maçlarını bitmemiş yüklemeleri, videoları ve son analizleriyle gönderir. Kişi başka bir telefonda giriş yapınca ya da uygulamayı yeniden kurunca istemci maçları bu listeden geri alır. Daha eski bir sunucu bu çağrıya `405 METHOD_NOT_ALLOWED` döner. Öbür uçların hiçbiri ve veritabanının yapısı değişmedi. Android uygulaması listeyi 0.11.0 sürümünden beri okur. Uygulamanın 0.10 sürümleri bu sunucuyla çalışır ve listeyi sormaz.

| Uç | Görev | Başarı | Hatalar |
|---|---|---|---|
| `GET /health` | Sunucu, model ve ffprobe durumu, boyut sınırları. Oturum istemez | 200 | |
| `GET /matches` | Hesabın kişisel maçlarını bitmemiş yüklemeleri, videoları ve son analizleriyle listeler | 200 | 401 |
| `POST /matches` | İki farklı takım adıyla maç açar. Sunucu kimliği üretir | 201 | 401, 422 |
| `PUT /matches/{id}` | Maçı istemcinin seçtiği kimlikle açar ya da o kimlikteki maçı döner | 201, 200 | 401, 403, 422 |
| `GET /matches/{id}` | Maçı okur | 200 | 401, 403, 404 |
| `PUT /matches/{id}/rules` | Sunucunun maçın setlerini saydığı kuralı değiştirir. İstek istemcinin sunucudan son okuduğu kuralı da taşır | 200 | 401, 403, 404, 409, 422 |
| `DELETE /matches/{id}` | Maçı ve sunucunun o maç için tuttuğu her şeyi siler | 204 | 401, 403, 404, 409 |
| `POST /matches/{id}/uploads` | Yükleme oturumu açar. Hesabın aynı dosya için bitmemiş yüklemesi varsa onu döner | 201, 200 | 401, 403, 404, 409, 422, 507 |
| `GET /uploads/{id}` | Sunucudaki offset ve durumu verir (devam için) | 200 | 401, 403, 404 |
| `PUT /uploads/{id}/chunks?offset=n` | En çok 4 MiB'lık parça yükler | 200 | 400, 401, 403, 404, 409, 413, 507 |
| `POST /uploads/{id}/complete` | SHA-256 ve dosya doğrulaması yapar, videoyu kaydeder | 200 | 401, 403, 404, 409, 422 |
| `DELETE /uploads/{id}` | Bitmemiş yüklemeden vazgeçer ve baytlarını siler | 204 | 401, 403, 404, 409 |
| `GET /videos/{id}` | Video durumu, hash ve kalite raporu | 200 | 401, 403, 404 |
| `GET /videos/{id}/quality` | Yalnız kalite raporu | 200 | 401, 403, 404 |
| `POST /videos/{id}/quality` | Doğrulanamamış videonun dosya kontrolünü yeniden çalıştırır | 200 | 401, 403, 404, 409 |
| `DELETE /videos/{id}` | Videoyu, kaydını ve o videonun analiz işlerini siler. Maç kaydı kalır | 204 | 401, 403, 404 |
| `POST /videos/{id}/analyses` | Analiz işi açar. Analizör seçili değilse bunu bildirir | 202 | 401, 403, 404, 409, **503** |

## Maç kimliği

`PUT /matches/{id}` gövdesi `POST /matches` gövdesiyle aynıdır. Kimlik küçük harfli ve tireli bir UUID olmalıdır. Sunucu başka bir biçimi `422 MATCH_ID_INVALID` ile reddeder.

- Sunucu o kimlikte maç yoksa maçı isteği gönderen hesabın kişisel maçı olarak açar ve `201` döner. Maç varsa sunucu maçı değiştirmeden sahibine `200` ile döner. İstemci aynı çağrıyı güvenle yineleyebilir. Başka bir hesap o kimliğe `403 NOT_A_MEMBER` alır ve sunucu hiçbir şey yazmaz.
- Android uygulaması kimliği kendisi üretir ve ilk isteği göndermeden önce telefona kaydeder. İlk isteğin yanıtı kaybolsa da uygulama maçı adresleyebilir: Uygulama aynı kimlikle çağrıyı yineler ya da `DELETE /matches/{id}` ile maçı siler.
- `POST /matches` kimliği yalnız yanıtta verir. Yanıtı kaybolan bir `POST` sunucuda bir maç bırakır ve istemci o maçı ancak `GET /matches` listesinde bulur. Yeni istemciler bu yüzden `PUT` kullanır.

## Yükleme

`POST /matches/{id}/uploads` gövdesi: `fileName`, `sizeBytes`, `mimeType`, `rightsAttested: true`, `allowTraining: false`, isteğe bağlı `clientSha256` (64 küçük hex karakter).

- `rightsAttested` kullanıcının beyanıdır, hak kanıtı değildir.
- `allowTraining: true` reddedilir. Eğitim izni ayrı bir onay akışı ister ve o akış henüz yoktur.
- Parça offset'i yanlışsa sunucu `409 OFFSET_MISMATCH` ve `details.expectedOffset` döner. İstemci o offset'ten devam eder.
- `complete` çağrısı dosyanın tamamı gelmeden `409 UPLOAD_INCOMPLETE` döner.
- `clientSha256` verildiyse sunucu sakladığı baytların özetini onunla karşılaştırır. Uyuşmazlıkta `422 UPLOAD_CHECKSUM_MISMATCH` döner, oturumu offset 0'a alır ve istemci dosyayı yeniden gönderir.
- Aynı oturum için tekrarlanan `complete` aynı videoyu döner.
- Doğrulama sürerken gelen ikinci `complete` çağrısı `409 UPLOAD_FINALIZING` döner. Sunucu süren bir doğrulamayı başlangıcından sonra 15 dakika açık kaldığında terk edilmiş sayar ve sonraki çağrıda işi devralır. Kapanış ya da çökme bir doğrulamayı yarıda keserse sunucu açılıştan sonraki ilk çağrıda işi hemen devralır. Sunucu bir doğrulamayı devralınca eski isteğe `409 UPLOAD_FINALIZING` döner. Sunucu eski istek için video yazmaz, yükleme kaydını değiştirmez ve özet uyuşmazlığında dosyayı boşaltmaz.
- Sunucu bir parçayı yazarken kesilirse kayıtlı offset geçerlidir. Sonraki parça fazla baytların üzerine yazar. Diskteki dosya kayıtlı offset'ten kısaysa sunucu offset'i diskteki boyuta çeker ve `409 OFFSET_MISMATCH` ile bildirir.
- `DELETE /uploads/{id}` yarım kalan yüklemeyi kapatır (`ABORTED`). Videoya dönüşmüş yükleme için `409 UPLOAD_COMPLETED` döner; o durumda video silinir.
- İstemci aynı hesapla aynı maç için aynı dosyanın yüklemesini yeniden isterse (aynı `clientSha256`, `sizeBytes`, `fileName` ve `mimeType`) ve o yükleme hâlâ `UPLOADING` durumundaysa sunucu yeni bir yükleme açmaz. Sunucu var olan yüklemeyi `200` ile ve `nextOffset` değeriyle döner ve sınırları yeniden denetlemez. Yükleme başlatan isteğin yanıtı kaybolsa da sunucu dosyayı böylece bir kez sayar.
- Sunucu yüklemeyi istemcinin bildirdiği boyutla sayar. Sunucu kayıt koduyla açılan bir hesabın kişisel maç videolarına ve yarım yüklemelerine en çok 8 GiB, kodsuz açılan bir hesabınkine en çok 4 GiB ayırır. Sunucu kodsuz açılan bir hesaptan aynı anda tek bir yarım yükleme kabul eder. Sunucu bütün hesapların kişisel maç videolarına birlikte en çok 40 GiB ayırır. Sınırı aşan yükleme başlamaz ve sunucu `409 QUOTA_EXCEEDED` döner. Yanıt `details.scope` ve `details.limitBytes` taşır. Hesabın sınırında yanıt `details.usedBytes` de taşır ([API_V1.md](API_V1.md) bölüm 10).
- Sunucu yeni yüklemenin boyutunu ve bitmemiş yüklemelerin henüz gelmeyen baytlarını diskteki boş yerden düşer. Kalan yer `VOLLEYSTAT_DISK_FLOOR_GIB` sınırının (varsayılan 20 GiB) altına inecekse sunucu `507 STORAGE_FULL` döner. Bir parça boş yeri bu sınırın yarısının altına indirecekse sunucu parçayı yazmaz ve yine `507 STORAGE_FULL` döner. Yanıt yalnız sınırı taşır (`details.floorBytes`).
- Sunucu yüklemenin son dokunuş zamanını yükleme başlarken ve her parçada günceller. Sunucu son dokunuştan sonra açık kaldığı toplam bir gün boyunca parça almayan yüklemeyi kapatır ve kapalı kaldığı süreyi saymaz (bölüm "Silme ve saklama").

## Video durumu ve kalite raporu

`complete` yanıtı ve `GET /videos/{id}`:

```json
{
  "id": "…", "videoId": "…", "matchId": "…", "status": "READY",
  "sizeBytes": 123456, "sha256": "…",
  "quality": {
    "videoId": "…", "status": "READY", "rejectCode": null,
    "media": {"container": "video/mp4", "codec": "h264", "durationMs": 5000,
              "width": 1280, "height": 720, "rotation": 0, "fpsAverage": 30.0, "fpsNominal": 30.0},
    "warnings": [],
    "probeVersion": "ffprobe-v2",
    "sceneChecks": {"courtVisible": {"value": null, "status": "NOT_MEASURED"}, "…": "…"}
  }
}
```

| `status` | Anlamı |
|---|---|
| `READY` | Dosya oynatılabilir bir video. Analize uygun. |
| `QUARANTINED` | Dosya saklandı ama analiz edilemez. Neden `rejectCode` alanındadır. |
| `STORED_UNVALIDATED` | Dosya kontrolü çalışamadı (ffprobe yok ya da zaman aşımı). Video analiz edilemez. `POST /videos/{id}/quality` kontrolü yeniden dener. |

| `rejectCode` | Neden |
|---|---|
| `NOT_A_VIDEO` | İmza MP4/MOV ya da WebM/MKV değil, ya da dosyada video akışı yok |
| `VIDEO_CORRUPT` | Dosya bozuk ya da yarım. Sunucu başlıkları, MP4 kutu boyutlarını ve videonun son saniyelerindeki paketleri kontrol eder. |
| `UNSUPPORTED_CODEC` | Codec H.264, HEVC, VP8, VP9, AV1 dışında |
| `VIDEO_DURATION_INVALID` | Süre okunamadı ya da 12 saati aşıyor |
| `PROBE_UNAVAILABLE` | ffprobe kurulu değil |
| `PROBE_TIMEOUT` | Dosya kontrolü süresinde bitmedi. Dosya bozuk sayılmaz, kontrol yeniden denenebilir. |

Uyarılar videoyu reddetmez, daha düşük bir kalite katmanına koyar: `LOW_RESOLUTION` (kısa kenar 720 pikselden az), `LOW_FRAME_RATE` (23,5 fps altı; 23,976 fps kabul edilir), `PORTRAIT_ORIENTATION`, `VARIABLE_FRAME_RATE`, `CONTAINER_MISMATCH` (beyan edilen tür dosyanın gerçek kapsayıcısıyla uyuşmuyor).

`sceneChecks` altındaki her alan `NOT_MEASURED` döner. Sunucu sahanın, topun ya da kamera sabitliğinin görünürlüğünü ölçmez. Bu alanlar ölçüm eklenene kadar değer taşımaz.

## Silme ve saklama

Sunucu aldığı veriyi bir silme çağrısı gelene kadar saklar. Sunucu iki tür kaydı ise kendisi siler:

- Sunucu son dokunuştan sonra açık kaldığı toplam bir gün boyunca parça almayan yüklemeyi kapatır ve baytlarını siler. Sunucu kapalı kaldığı süreyi saymaz.
- Sunucu katılma kayıtlarını sınırlı bir süre tutar. Kapanan bir katılma denemesi 24 saat, kapanan bir davet 30 gün, davetle açılan bir hesabın kayıt notu 7 gün kalır. Bu üç süre takvim saatiyle işler. Kayıt notu daveti oluşturan hesabı, yeni hesabı ve kayıt anını taşır. Sunucu bu notlarla bir kişinin davetleriyle açılan hesapları sayar.

| Çağrı | Sunucunun sildiği | Sunucuda kalan |
|---|---|---|
| `DELETE /matches/{id}` | Maç kaydı (takım adları, maç adı, tarih, salon, tür), maçın bütün yükleme kayıtları ve baytları, videolar, analiz işleri, ralliler, inceleme kartları, kararlar ve istek anahtarları | Hiçbir şey |
| `DELETE /videos/{id}` | Video kaydı ve baytları, o videonun analiz işleri, rallileri, kartları ve kararları | Maç kaydı ve `DELETED` durumundaki yükleme kaydı |
| `DELETE /uploads/{id}` | Bitmemiş yüklemenin baytları | Maç kaydı ve `ABORTED` durumundaki yükleme kaydı |
| Dakikalık tarama (çağrı yok) | Sunucunun açık kaldığı toplam bir gün boyunca parça almayan yüklemenin ve aynı süre boyunca bitmeyen doğrulamanın baytları | Maç kaydı ve `ABORTED` durumundaki yükleme kaydı |
| Dakikalık tarama (çağrı yok) | 24 saat önce kapanan katılma denemeleri, 30 gün önce kapanan davetler, 7 günlük kayıt notları | Kişinin takım üyeliği ve hesabı |
| `POST /me/delete` | Hesap, oturumları, telefon anahtarları, takım üyelikleri, takımlardaki engelleri, katılma denemeleri, davet kayıtlarındaki ve kayıt notlarındaki kimliği, hesaba ait kişisel maçların her şeyi (`DELETE /matches/{id}` gibi) ve hesabın tek üyesi olduğu takımlar (`DELETE /teams/{id}` gibi) | Hiçbir hesaba bağlı olmayan (`LEGACY`) maçlar ve başka üyesi olan takımlar (kaptanlık en erken katılan öteki üyeye geçer ve takımın açık daveti açık kalır) |
| `DELETE /teams/{id}` | Takım kaydı (ad, etiket, maç günü, logo), yer havuzu, üyelikler, engeller, davetler ve katılma denemeleri | Takımın davetleriyle açılan hesaplar ve 7 günleri dolana kadar kayıt notları |
| `DELETE /teams/{id}/logo` | Logonun iki resmi | Takım kaydı |

Operatör veritabanının kopyalarını açtıysa sunucu her silmeden sonra kopyaları da yeniler (ADR-0125):

- Sunucu silmeden sonra 15 saniye içinde yeni bir kopya almaya başlar ve yeni kopya tamamlanınca silmeden önceki kopyaların hepsini siler. Silme isteği yeni kopyayı beklemez. O anda bir kopya sürüyorsa yanıt en çok yaklaşık 3 saniye gecikir. Bir kopya başarısız olduysa sunucu 10 dakika sonra yeniden dener.
- Kopya klasörü yerinde yoksa sunucu bunu günlüğe yazar, eski kopyaları veritabanında kayıtlı tutar ve klasör geri gelince işi tamamlar. Bu kayıt sunucu yeniden başlayınca da durur.
- Operatör eski bir kopyayı geri yüklediyse sunucu biri bir şey silene kadar daha yeni kopyalara dokunmaz. Ondan sonra sunucu onları da siler. Geri yüklenen sunucu kopyanın bildiği her klasöre bir kez bakar ve silmeyi orada da uygular. Kopya klasörü ayarı olmayan sunucu o klasörlere ancak operatör `backup --to` komutunu çalıştırınca döner.
- Kopya oturumları, telefon anahtarlarını, tek kullanımlık kodları, davetleri, katılma denemelerini ve videoları içermez.
- Sunucu bir kopyayı işletim sisteminin silme çağrısıyla siler. SSD silinen baytları bir süre tutabilir ve bulut hizmeti eşitlediği klasörün eski sürümlerini saklayabilir. Sunucu ikisini de denetleyemez.

`DELETE /matches/{id}` kuralları:

- Sunucu bütün satırları tek veritabanı işleminde siler. Sunucu dosyaları işlemi onaylamadan hemen önce kaldırır, çünkü silme geride dosya bırakmamalıdır. Onay başarısız olursa satırlar dosyaları olmadan geri gelir ve istemci aynı çağrıyı yineleyince sunucu onları da siler.
- Sunucu silinen satırların üzerine veritabanı dosyasında sıfır yazar (`PRAGMA secure_delete`) ve silmeden sonra veritabanı günlüğünü boşaltır. Silinen takım adları ve kararlar veritabanı dosyalarından okunamaz. O anda başka bir istek veritabanını okuyorsa günlük bir sonraki silmede ya da son bağlantı kapanınca boşalır. Bunun bir sınırı vardır: SQLite bir satırı başka bir sayfaya taşıyınca eski yerinde metin parçası kalabilir ve `secure_delete` o parçayı temizlemez (ADR-0125).
- Sunucu maçın bir yüklemesini doğruluyorsa `409 UPLOAD_FINALIZING` döner ve hiçbir şeyi silmez. İstemci doğrulama bitince yeniden dener. Sunucu süren bir doğrulamayı başlangıcından sonra 15 dakika açık kaldığında terk edilmiş sayar ve o durumda maçı siler. Kapanış ya da çökme bir doğrulamayı yarıda keserse sunucu açılıştan sonra gelen silme isteğinde maçı hemen siler.
- Sunucu çalışan analiz işini durdurur. Sunucu iş satırını sildiği için iş hiçbir şey yazamaz.
- Silinen maç için `GET /matches/{id}` ve ikinci bir `DELETE /matches/{id}` çağrısı `404 MATCH_NOT_FOUND` döner.
- Yalnız maçın sahibi maçı silebilir. Başka bir hesap `403 NOT_A_MEMBER` alır. Hiçbir hesaba bağlı olmayan (`LEGACY`) bir maçı silmek isteyen her hesap da aynı yanıtı alır. Operatör `LEGACY` maçları `python -m app.admin legacy --delete` komutuyla siler.
- Android uygulaması "Maçı sil" ve "Yüklemeyi iptal et" işlerinde yalnız bu ucu çağırır. Uygulama maçı telefondan yalnız `204` ya da `404 MATCH_NOT_FOUND` yanıtından sonra kaldırır. Uygulama başka her yanıtı ve yanıtsız kalan çağrıyı silinmemiş sayar ve nedenini ekrana yazar. Uygulama `403 NOT_A_MEMBER` yanıtını da silinmemiş sayar. Uygulama erişimi olmayan bir maçı yalnız telefondan kaldırabilir ve bunun için sunucuya istek göndermez.
- Sunucu 0.2 önizlemesinin eski dosya düzenindeki baytları da siler (`videos/<id>.bin` ve `uploads/<id>.part`).

## Analiz

`POST /videos/{id}/analyses`:

- Video `READY` değilse `409 VIDEO_NOT_READY`.
- Sunucuda analizör seçili değilse `503 MODEL_NOT_CONFIGURED`. Sunucu bu durumda tahmin üretmez. Varsayılan durum budur.
- Analizör seçiliyse sunucu bir analiz işi açar. İşin durumları, inceleme kartları ve rapor [API_V1.md](API_V1.md) belgesindedir.

## Hata biçimi

Sunucu hataları bu zarfla döner. Yalnız `500` yanıtı zarf taşımaz: Sunucu beklemediği bir hatada ve kapanırken 2 saniyede bitmeyen bir istekte düz metin bir `500` döner. Tanımsız adres `NOT_FOUND`, yanlış yöntem `METHOD_NOT_ALLOWED` kodunu taşır.

```json
{"error": {"code": "OFFSET_MISMATCH", "message": "…", "details": {"expectedOffset": 3}}}
```

## Bilinen sınırlar

- Tek süreç, tek bilgisayar. Eşzamanlı çok süreçli kullanım desteklenmez.
- Sunucu istemcinin bıraktığı bir yüklemeyi ancak açık kaldığı toplam bir günün sonunda siler. Sunucu her gece kapanıyorsa yüklemeyi takvimde bir günden daha geç siler. O zamana kadar sunucu yüklemeyi istemcinin bildirdiği boyutla hesabın ve sunucunun sınırına sayar ve henüz gelmeyen baytlarını diskteki boş yerden düşer. İstemci yüklemeden daha önce vazgeçerse `DELETE /uploads/{id}` ya da `DELETE /matches/{id}` çağırır.
- Sunucu boş disk yerini yükleme başlarken ve her parçada okur. Başka bir program diski bu arada doldurursa yükleme yarıda kalabilir.
- `POST /matches` kullanan bir istemci yanıtı kaybederse sunucuda kimliğini bilmediği bir maç bırakır ve onu ancak `GET /matches` listesinde bulur. `PUT /matches/{id}` bu boşluğu kapatır ve Android uygulaması yalnız onu kullanır.
- Sunucu silinen dosyanın diskteki bloklarının üzerine yazmaz. Dosya sistemi o blokları yeniden kullanana kadar bir disk kurtarma aracı video baytlarını bulabilir.
- Dosya kontrolü videonun tamamını çözmez. Ortasındaki bozuk kareleri yakalamaz.
- Sunucu klip kesmez. `GET /videos/{id}/content` videonun tamamını `Range` desteğiyle sunar ve istemci klip aralığını kendisi oynatır.
- Nihai ürün sözleşmesi bundan geniştir. Fark [GAP_ANALYSIS.md](GAP_ANALYSIS.md) içindedir.
