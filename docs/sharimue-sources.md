# Sharimue — источники новых голосовых ассетов

Новые файлы `voice_ru_*.wav` (100 шт.) — разговорные русскоязычные мемы/реакции,
отобранные из общедоступных звуковых кнопок MyInstants (раздел `index/ru`, страницы 1–50).
Отбор проводился по названиям, автоматическому распознаванию речи и анализу сигнала,
без ручного прослушивания. Поэтому отсутствие фоновой музыки и иного неречевого
сопровождения не гарантируется, как и полное отсутствие песен, музыкальных фрагментов,
фонк/bass-boosted-ремиксов, звуковых эффектов и дублей среди включённых файлов.
Ссылки в таблице фиксируют происхождение каждого файла; права на распространение
не проверены.

Обработка: декодирование MP3 в mono 22050 Гц, удаление только краевой тишины
(ниже −45 dBFS, с запасом 20 мс), нормализация пика к −1 dBFS, 5 мс косинусные фейды,
PCM_16 WAV; `rmsDb` в `SharimueBankManifest.kt` измерен по итоговому WAV.

## Очистка записей

Исходники для этого прохода — 251 WAV из коммита `73d0273eb`. Они побайтно
совпадают с распакованным банком до очистки. У двух уже очищенных сирен
имена файлов содержат идентификаторы Freesound:
[police.wav, guitarguy1985](https://freesound.org/people/guitarguy1985/sounds/70936/)
и [Police Siren, TitanKaempfer](https://freesound.org/people/TitanKaempfer/sounds/746302/).
Эти две записи оставлены как есть. Внешние записи не подменяют исходные файлы.

В 19 сигналах, сиренах и фразах СГУ ослаблены низкочастотный фон и шум
вне основных полос сигнала. В 47 голосовых записях и трёх мемах применена
мягкая спектральная маска по оценке RNNoise с сохранением фазы оригинала.
У 18 коротких фрагментов PACK после паузы заглушены обрывки следующего звука.
Порядок, длина и формат всех записей сохранены, `rmsDb` пересчитан по PCM.
Проверка по сигналу и спектрограммам не заменяет прослушивание. Таблица ниже
описывает источники первоначальной подборки, а не новые загрузки.

## Упаковка банка

Исходные WAV больше не лежат в репозитории: они упакованы в один ресурс
`shared/src/commonMain/composeResources/files/sharimue/bank.bin` в порядке
`SharimueBankManifest.kt`, а смещения и длины срезов хранит сгенерированный
`shared/src/commonMain/kotlin/com/metrolist/shared/sharimue/SharimueBankIndex.kt`.
Для правок или новых сэмплов распакуйте банк, измените WAV и манифест и пересоберите его:

```sh
python3 scripts/pack_sharimue_bank.py --unpack shared/src/commonMain/composeResources/files/sharimue
python3 scripts/pack_sharimue_bank.py
python3 scripts/pack_sharimue_bank.py --verify
```

После пересборки удалите распакованные WAV из `shared/src/commonMain/composeResources/files/sharimue/`,
чтобы в ресурсах остался только `bank.bin`.

| Файл | Источник |
|---|---|
| `voice_ru_a_mne_pofig.wav` | [а мне пофиг](https://www.myinstants.com/en/instant/a-mne-pofig-97006/) |
| `voice_ru_a_nu_ka_stoi.wav` | [А ну ка стой](https://www.myinstants.com/en/instant/a-nu-ka-stoi-2924/) |
| `voice_ru_a_vot_tak_mne_nravitsya.wav` | [Ооо а вот так мне нравится](https://www.myinstants.com/en/instant/ooo-a-vot-tak-mne-nravitsia-82592/) |
| `voice_ru_aleksei_vam_zvonyat.wav` | [Алексей вам кто-то звонит](https://www.myinstants.com/en/instant/aleksei-vam-kto-to-zvonit-41850/) |
| `voice_ru_an_u_chiki_briki.wav` | [а ну чики брики](https://www.myinstants.com/en/instant/a-nu-chiki-briki-73433/) |
| `voice_ru_ay_bolno_v_noge.wav` | [Ай больно в ноге !](https://www.myinstants.com/en/instant/ai-bolno-v-noge-58738/) |
| `voice_ru_bozhe_pomilui.wav` | [боже помилуй](https://www.myinstants.com/en/instant/bozhe-pomilui-48014/) |
| `voice_ru_bratishka_pokushat_prines.wav` | [Братишка я тебе покушать принес](https://www.myinstants.com/en/instant/bratishka-ia-tebe-pokushat-prines-72798/) |
| `voice_ru_byt_printsem.wav` | [быть принцем не так уж легко](https://www.myinstants.com/en/instant/byt-printsem-ne-tak-uzh-legko-97568/) |
| `voice_ru_chert_poberi_takoe_nesesh.wav` | [Да Что Ты Чёрт Побери Такое Несёшь](https://www.myinstants.com/en/instant/da-chto-ty-chiort-poberi-takoe-nesiosh-15046/) |
| `voice_ru_chto_eto_s_ebalom.wav` | [Deko ого, а что это](https://www.myinstants.com/en/instant/deko-ogo-a-chto-eto-99173/) |
| `voice_ru_chto_ty_nesesh.wav` | [Что ты несешь?](https://www.myinstants.com/en/instant/chto-ty-nesesh-17948/) |
| `voice_ru_chto_ty_sdelal_korova.wav` | [Soundpad Что ты сделал корва](https://www.myinstants.com/en/instant/soundpad-chto-ty-sdelal-korva-52180/) |
| `voice_ru_chto_za_huyinya.wav` | [6ля, че за xуйня](https://www.myinstants.com/en/instant/6lia-che-za-xuinia-30272/) |
| `voice_ru_da_idi_ty_uzhe.wav` | [Да иди ты уже бл@ть](https://www.myinstants.com/en/instant/da-idi-ty-uzhe-bl-t-74765/) |
| `voice_ru_da_ladno.wav` | [да ладно (Якубович)](https://www.myinstants.com/en/instant/da-ladno-iakubovich-67230/) |
| `voice_ru_da_nu_nahuy.wav` | [Да ну нах](https://www.myinstants.com/en/instant/da-nu-nakh-71036/) |
| `voice_ru_da_vsem_nasrat.wav` | [О, Боже мой, да всем насрать](https://www.myinstants.com/en/instant/o-bozhe-moi-da-vsem-nasrat-47851/) |
| `voice_ru_davai_po_novoi_misha.wav` | [Давай по новой Миша все хуйня](https://www.myinstants.com/en/instant/davai-po-novoi-misha-vse-khuinia-12995/) |
| `voice_ru_dimka_idi_nahuy.wav` | [Димка, мальчик мой иди нах#й!](https://www.myinstants.com/en/instant/dimka-malchik-moi-idi-nakh-i-75744/) |
| `voice_ru_dobejal_do_tualeta.wav` | [Пук слава богу добежал до туалета](https://www.myinstants.com/en/instant/puk-slava-bogu-dobezhal-do-tualeta-84032/) |
| `voice_ru_eh_ty_suka.wav` | [Mellstroy \| эх ты сука](https://www.myinstants.com/en/instant/mellstroy-ekh-ty-suka-7194/) |
| `voice_ru_est_probitie.wav` | [Есть пробитие!](https://www.myinstants.com/en/instant/est-probitie-73328/) |
| `voice_ru_eto_ne_pensy_podstavili.wav` | [да это не я пeнисы](https://www.myinstants.com/en/instant/da-eto-ne-ia-penisy-10395/) |
| `voice_ru_eto_pizdets.wav` | [кизару это пиздец](https://www.myinstants.com/en/instant/kizaru-eto-pizdets-96621/) |
| `voice_ru_hochu_vkusno_i_tochka.wav` | [Я хочу вкусно и точка](https://www.myinstants.com/en/instant/ia-khochu-vkusno-i-tochka-78085/) |
| `voice_ru_izvini_no_net.wav` | [извини но нет](https://www.myinstants.com/en/instant/izvini-no-net-98014/) |
| `voice_ru_kak_vo_vtorom_team_fortress.wav` | [класс прям как во втором team fortress](https://www.myinstants.com/en/instant/klass-priam-kak-vo-vtorom-team-fortress-25511/) |
| `voice_ru_kakaya_eshche_fizhma.wav` | [Какая ещё ФИЖМА???](https://www.myinstants.com/en/instant/kakaia-eshchio-fizhma-98592/) |
| `voice_ru_kisi_kisi_myau.wav` | [Киси Киси Мяу Мяу Василиса](https://www.myinstants.com/en/instant/kisi-kisi-miau-miau-vasilisa-29609/) |
| `voice_ru_korolya_ne_ubit.wav` | [Короля не убить](https://www.myinstants.com/en/instant/korolia-ne-ubit-81789/) |
| `voice_ru_krasava_marat.wav` | [красава марат](https://www.myinstants.com/en/instant/krasava-marat-71447/) |
| `voice_ru_krasotishche_kakaya.wav` | [Красотище какая!](https://www.myinstants.com/en/instant/krasotishche-kakaia-48400/) |
| `voice_ru_kto_kuda_a_ya_po_syebam.wav` | [кто куда а я по съёбам](https://www.myinstants.com/en/instant/kto-kuda-a-ia-po-siobam-2266/) |
| `voice_ru_leitenant_on_zdes.wav` | [Лейтенант он здесь](https://www.myinstants.com/en/instant/leitenant-on-zdes-7780/) |
| `voice_ru_mainkraft_eto_moya_zhizn.wav` | [майнкрафт это моя жизнь](https://www.myinstants.com/en/instant/mainkraft-eto-moia-zhizn-39934/) |
| `voice_ru_misha_ty_chto_puknul.wav` | [миша ты что пукнул?](https://www.myinstants.com/en/instant/misha-ty-chto-puknul-13273/) |
| `voice_ru_mne_pofig_ya_mops.wav` | [мне пофиг я мопс](https://www.myinstants.com/en/instant/mne-pofig-ia-mops-34852/) |
| `voice_ru_moi_nachalnik.wav` | [Мой начальник...](https://www.myinstants.com/en/instant/moi-nachalnik-20307/) |
| `voice_ru_na_ebanyi_taiming.wav` | [ТАЙМИНГ s1mple](https://www.myinstants.com/en/instant/taiming-s1mple-69667/) |
| `voice_ru_nahuy_ya_syuda_prishel.wav` | [Бл* нах*й я сюда пришел](https://www.myinstants.com/en/instant/bl-nakh-i-ia-siuda-prishel-23283/) |
| `voice_ru_nahuya_tebe_telefon.wav` | [На#уя тебе телефон](https://www.myinstants.com/en/instant/na-uia-tebe-telefon-77417/) |
| `voice_ru_ne_nado_dyadya.wav` | [Не надо дядя, няя~](https://www.myinstants.com/en/instant/ne-nado-diadia-niaia-42423/) |
| `voice_ru_ne_znayu.wav` | [не знаю кава](https://www.myinstants.com/en/instant/ne-znaiu-kava-58993/) |
| `voice_ru_nespravedlivost.wav` | [Аааааааа несправедливость](https://www.myinstants.com/en/instant/aaaaaaaa-nespravedlivost-21804/) |
| `voice_ru_net_eto_patrik.wav` | [Нет это патрик](https://www.myinstants.com/en/instant/net-eto-patrik-74559/) |
| `voice_ru_neuvazhenie.wav` | [неувожение](https://www.myinstants.com/en/instant/neuvozhenie-35292/) |
| `voice_ru_nihue_sebe.wav` | [нихуя себе](https://www.myinstants.com/en/instant/nikhuia-sebe-27537/) |
| `voice_ru_no_zato_est_ideya.wav` | [есть идея](https://www.myinstants.com/en/instant/est-ideia-82175/) |
| `voice_ru_nuzhdiki.wav` | [Нуждики (свит мужчины а потом крик ха).](https://www.myinstants.com/en/instant/nuzhdiki-svit-muzhchiny-a-potom-krik-kha-80498/) |
| `voice_ru_nyuhai_bystree.wav` | [Нюхай быстрее дура](https://www.myinstants.com/en/instant/niukhai-bystree-dura-96339/) |
| `voice_ru_o_privet.wav` | [О, Привет! (Oh, Hello!)](https://www.myinstants.com/en/instant/o-privet-oh-hello-90696/) |
| `voice_ru_odin_banan.wav` | [один банан](https://www.myinstants.com/en/instant/odin-banan-35907/) |
| `voice_ru_ohaeshechki_sempai.wav` | [охаешечки даттебаешечки семпай! (Dota 2)](https://www.myinstants.com/en/instant/okhaeshechki-dattebaeshechki-sempai-dota-2-83494/) |
| `voice_ru_opyat_rabota.wav` | [Опять работа](https://www.myinstants.com/en/instant/opiat-rabota-72897/) |
| `voice_ru_otkazano.wav` | [Меллстрой отказано](https://www.myinstants.com/en/instant/mellstroi-otkazano-91876/) |
| `voice_ru_otkis_malchik.wav` | [Откис мальчик кава](https://www.myinstants.com/en/instant/otkis-malchik-kava-75755/) |
| `voice_ru_patrik.wav` | [Пэтрик](https://www.myinstants.com/en/instant/petrik-17731/) |
| `voice_ru_po_lbu_ne_dalo.wav` | [По лбу не дало?](https://www.myinstants.com/en/instant/po-lbu-ne-dalo-10537/) |
| `voice_ru_podarki_ot_eldorado.wav` | [Откройте это подарки от эльдорадо](https://www.myinstants.com/en/instant/otkroite-eto-podarki-ot-eldorado-74814/) |
| `voice_ru_podpisat_petitsiyu.wav` | [Петиция](https://www.myinstants.com/en/instant/petitsiia-79599/) |
| `voice_ru_poehali_yopt.wav` | [Mellstroy - поехали ёптэ](https://www.myinstants.com/en/instant/mellstroy-poekhali-iopte-63591/) |
| `voice_ru_pora_srat.wav` | [8:08, пора срать!](https://www.myinstants.com/en/instant/8-08-pora-srat-62530/) |
| `voice_ru_potselui_moi_roliksy.wav` | [поцелуй мои роликсы сучкв](https://www.myinstants.com/en/instant/potselui-moi-roliksy-suchkv-40653/) |
| `voice_ru_privet_pupsik.wav` | [Привет пупсик](https://www.myinstants.com/en/instant/privet-pupsik-19085/) |
| `voice_ru_prodolzhenie_sleduet.wav` | [смех смехс](https://www.myinstants.com/en/instant/smekh-smekhs-89385/) |
| `voice_ru_pult_ot_yaderki.wav` | [просто дайте мне пульт от ядерки 2](https://www.myinstants.com/en/instant/prosto-daite-mne-pult-ot-iaderki-2-76461/) |
| `voice_ru_s_pisyunom_poigrai.wav` | [с писюном блин поиграй](https://www.myinstants.com/en/instant/s-pisiunom-blin-poigrai-45889/) |
| `voice_ru_salyut_eblany_batya_doma.wav` | [Салют ебланы. Батя дома Billy Butcher I The Boys](https://www.myinstants.com/en/instant/saliut-eblany-batia-doma-billy-butcher-i-the-boys-60617/) |
| `voice_ru_sbroshu_250000_tonn.wav` | [Я сброшу на вас 250000 тонн тротила](https://www.myinstants.com/en/instant/ia-sbroshu-na-vas-250000-tonn-trotila-5536/) |
| `voice_ru_skolko_nemalo.wav` | [Сколько? Немало](https://www.myinstants.com/en/instant/skolko-nemalo-95655/) |
| `voice_ru_skolko_skolko.wav` | [Mellstroy - сколько сколько](https://www.myinstants.com/en/instant/mellstroy-skolko-skolko-63147/) |
| `voice_ru_sladost_priyatnost_i_vkusnost.wav` | [Сладость, приятность и вкусность](https://www.myinstants.com/en/instant/sladost-priiatnost-i-vkusnost-79350/) |
| `voice_ru_slava_chto_ty_sdelal.wav` | [Слава что ты сделал](https://www.myinstants.com/en/instant/slava-chto-ty-sdelal-68961/) |
| `voice_ru_snimai_menya_na_kameru.wav` | [Снимай меня на камеру](https://www.myinstants.com/en/instant/snimai-menia-na-kameru-75731/) |
| `voice_ru_spasibo_dura.wav` | [спасибо дура](https://www.myinstants.com/en/instant/spasibo-dura-86641/) |
| `voice_ru_spasibo_horosho.wav` | [Спасибо хорошо мелстрой](https://www.myinstants.com/en/instant/spasibo-khorosho-melstroi-50123/) |
| `voice_ru_tank_unichtozhen.wav` | [Танк уничтожен](https://www.myinstants.com/en/instant/tank-unichtozhen-64412/) |
| `voice_ru_tebya_eto_ne_dolzhno.wav` | [А тебя это #бать не должно](https://www.myinstants.com/en/instant/a-tebia-eto-bat-ne-dolzhno-88937/) |
| `voice_ru_ty_che_ahuel_chto_li.wav` | [Аааааа ты че ахуел что ли](https://www.myinstants.com/en/instant/aaaaaa-ty-che-akhuel-chto-li-30230/) |
| `voice_ru_ty_che_nesesh_litvin.wav` | [Ты че несёшь литвин](https://www.myinstants.com/en/instant/ty-che-nesiosh-litvin-38064/) |
| `voice_ru_ty_chto_sovsem_tupoi.wav` | [Эй приятель, ты что совсем тупой?](https://www.myinstants.com/en/instant/ei-priiatel-ty-chto-sovsem-tupoi-88595/) |
| `voice_ru_ty_loh_i_kenty_tvoi.wav` | [ты лох и кенты твои](https://www.myinstants.com/en/instant/ty-lokh-i-kenty-tvoi-22063/) |
| `voice_ru_ty_pereputal_tehnik.wav` | [Ты по-моему перепутал, техник](https://www.myinstants.com/en/instant/ty-po-moemu-pereputal-tekhnik-72231/) |
| `voice_ru_tyazhelo.wav` | [Тяжело - Пророк Санбой](https://www.myinstants.com/en/instant/tiazhelo-prorok-sanboi-58726/) |
| `voice_ru_u_menya_bati_net.wav` | [А У МЕНЯ БАТИ НЕТ](https://www.myinstants.com/en/instant/a-u-menia-bati-net-56484/) |
| `voice_ru_ura_pobeda.wav` | [Ура, победа...](https://www.myinstants.com/en/instant/ura-pobeda-68869/) |
| `voice_ru_vadim_domoi.wav` | [вадим домой](https://www.myinstants.com/en/instant/vadim-domoi-8530/) |
| `voice_ru_vizhu_uebishche.wav` | [Вижу уёбище](https://www.myinstants.com/en/instant/vizhu-uiobishche-71381/) |
| `voice_ru_voobshche_pohuy.wav` | [Вообще похуй](https://www.myinstants.com/en/instant/voobshche-pokhui-1669/) |
| `voice_ru_vsya_eta_krov_mne.wav` | [вся-эта-кровь-мнее](https://www.myinstants.com/en/instant/vsia-eta-krov-mnee-59996/) |
| `voice_ru_vy_chto_patsany.wav` | [Вы что пацаны жить надоело](https://www.myinstants.com/en/instant/vy-chto-patsany-zhit-nadoelo-16955/) |
| `voice_ru_ya_ochen_ustal_boss.wav` | [я очень устал босс](https://www.myinstants.com/en/instant/ia-ochen-ustal-boss-5435/) |
| `voice_ru_ya_proshchayu_tebya.wav` | [Я прощаю тебя](https://www.myinstants.com/en/instant/ia-proshchaiu-tebia-55900/) |
| `voice_ru_ya_rodilsya.wav` | [Я родился!](https://www.myinstants.com/en/instant/ia-rodilsia-94942/) |
| `voice_ru_ya_uzhe_krasnyi.wav` | [Я уже красный](https://www.myinstants.com/en/instant/ia-uzhe-krasnyi-27234/) |
| `voice_ru_yasno_hueta.wav` | [Glad Valakas - Ясно — хуета](https://www.myinstants.com/en/instant/glad-valakas-iasno-khueta-1186/) |
| `voice_ru_yavnye_otkloneniya.wav` | [У тебя явные отклонения/SASAVOT](https://www.myinstants.com/en/instant/u-tebia-iavnye-otkloneniia-sasavot-60535/) |
| `voice_ru_yebanyi_rot_etogo_kazino.wav` | [Ёбаный рот этого казино.](https://www.myinstants.com/en/instant/iobanyi-rot-etogo-kazino-9064/) |
| `voice_ru_zanimatsya_matematike.wav` | [сейчас мы будем заниматься математике](https://www.myinstants.com/en/instant/seichas-my-budem-zanimatsia-matematike-16125/) |
