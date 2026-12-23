// What the scenarios of seed thousand-4 are about: things people book, since the set is only about notices that follow a booking.
// None of these topics, names or things is in the three earlier sets, whose format this keeps. Written from how such businesses
// write to people, not from the code that reads them.
import { T } from "./tongues.mjs";
import { topic } from "./topics.mjs";

export const TOPICS = [
  topic("escape outings", "Escape rooms; Locked in; Get us out", "Rooms to try and who comes", "escape rooms; puzzle rooms; team games / outings; friends; fun", "Bring reading glasses; Six at most; No phones",
    "escape room | escape,room,puzzle | escape room;puzzle;team;clues | The Clockmaker's Cellar; Submarine, sixty minutes; Vault Nine; The Missing Contessa | ticket appt",
    "murder mystery supper | mystery,murder,supper | murder mystery;supper;actors;clues | Death at the Dahlia Show; Who Shot the Butler; Poison in the Punchbowl | ticket"),
  topic("chimney hearth", "Chimney and stove; The stove; Ash and soot", "Sweeping, logs and stove parts", "chimney; wood stove; chimney sweeping; firewood / house; upkeep; heating", "Empty the ash pan; Dust sheet; Ask about the cowl",
    "chimney sweep visit | sweep,chimney,stove | chimney;sweep;flue;stove | Front room flue; Bird guard fitting; New rope seal for the stove; Smoke test | appt",
    "firewood delivery | firewood,logs,wood | firewood;logs;delivery;kindling | Kiln-dried logs, one crate; Ash logs, half load; Birch for the week | appt"),
  topic("icerink skating", "Ice skating; The rink; Cold bottoms", "Lessons and open sessions", "ice skating; skating rink; skating lessons / winter; exercise; outings", "Thick socks; Penguin helper for Odile; Size 38",
    "ice skating lesson | skating,ice,rink | ice skating;rink;lesson;coach | Backwards for beginners; Two-foot spins; Dawn ice; Edges and stops | appt ticket",
    "ice disco | ice,disco,skating | ice;disco;rink;skating | Penguin disco; Seventies on blades; Quiet skate, low lights | ticket"),
  topic("boats sea", "Boat trips; On the water; Sea legs", "Cruises and crossings", "boat trips; wildlife cruises; ferries / days away; sea; holidays", "Ginger biscuits; Oilskins; Sit at the back",
    "boat trip | boat,cruise,trip | boat trip;cruise;wildlife;skipper | Seal island cruise; Puffin run; Out to the wreck and back; Dolphin watch, two hours | ticket appt",
    "ferry crossing | ferry,crossing,sailing | ferry;crossing;sailing;port | Foot passengers to the island; Car and two, early boat; Overnight cabin, inside | ticket"),
  topic("balloon sky", "Ballooning; Up in a basket; Hot air", "Flights and what to wear", "hot air balloons; balloon flights / experiences; presents; sky", "Hair tied back; Weigh in the camera; Ring at 4 a.m.",
    "balloon flight | balloon,flight | balloon;flight;basket;pilot | Dawn lift for two; Valley float; Basket of four with breakfast | ticket appt",
    "balloon festival | balloon,festival,glow | balloons;festival;field;glow | Night glow; Mass launch from the show field; Tethered ups and downs | ticket"),
  topic("karting speed", "Karting; Go-karts; Need for speed", "Race slots and lap times", "karting; go-karts; karting sessions / racing; outings; birthdays", "Closed shoes; Beat 41.2; Gloves",
    "karting session | kart,karting,race | karting;race;track;helmet | Fifteen-minute sprint; Endurance in pairs; Junior cadets; Grand prix for eight | ticket appt",
    "track evening | track,karting,race | track;racing;laps;evening | Beat the marshal; Wet tyres special; Ladies' leaderboard | ticket"),
  topic("bakeclass oven", "Baking classes; Bread school; Floury hands", "Classes and starters", "baking classes; bread making; pastry courses / lessons; kitchen; food", "Own apron; Tubs for leftovers; Feed Clint the starter",
    "baking class | baking,bread,class,pastry | baking class;dough;bread;pastry | Bagels by hand; Rye and seeds; Croissants over two mornings; Flatbreads of four countries | appt ticket",
    "cake decorating course | cake,icing,course | cake;icing;piping;course | Buttercream roses; Royal icing, step by step; Tiers that stay up | ticket appt"),
  topic("floral stems", "Flower arranging; Stems; Buckets of blooms", "Workshops and deliveries", "flower arranging; floristry; flower workshops / flowers; home; presents", "Secateurs; Chicken wire; Moss from the bank",
    "flower workshop | flower,floristry,workshop | flowers;workshop;florist;wreath | Eucalyptus door ring; Hand-tied posy; Winter table garland; Dried flower hoop | ticket appt",
    "flower delivery | flower,bouquet,delivery | flowers;bouquet;delivery;card | Letterbox tulips; Two dozen ranunculus; Potted hyacinths, white | appt"),
  topic("airport flying", "Airport; Getting to the plane; Gate closes", "Parking, transfers and lounges", "airport; airport parking; airport transfers / journeys; holidays; flights", "Liquids bag; Passports in the blue wallet; Terminal 2!",
    "airport parking | parking,airport | airport;parking;car park;shuttle | Long stay, row K; Meet and greet; Park and ride, five days | ticket stay",
    "airport transfer | transfer,taxi,airport | transfer;airport;taxi;minibus | Minibus for seven; Early car, two cases; Shared shuttle to town | appt ticket"),
  topic("coachtrips outing", "Coach trips; Days out by coach; Back seat", "Trips and pick-up points", "coach trips; coach tours; day excursions / outings; seniors; seaside", "Flask; Sit on the left; Pick-up at the clock",
    "coach trip | coach,excursion,trip | coach;excursion;pick-up;driver | Christmas lights by coach; Gardens and a cream tea; Two castles before tea; Seaside and home again | ticket"
    , "sleeper coach | coach,overnight,travel | coach;overnight;seat;travel | Night coach north; Reclining seat, lower deck; Through service to the port | ticket"),
  topic("treehouse woods", "Treehouses; Cabins; Up a ladder", "Places to sleep in the woods", "treehouses; woodland cabins; cabin breaks / weekends; nature; stays", "Head torches; No kettle there; Bring slippers",
    "treehouse stay | treehouse,cabin,stay | treehouse;cabin;woodland;nights | The Rookery; Owl's Landing; High Beech Cabin; Ladder House | stay",
    "bushcraft day | bushcraft,woodland,fire | bushcraft;fire;woodland;shelter | Fire without matches; Shelter for a night; Carve your own spoon | ticket appt"),
  topic("inns beds", "Weekends away; Small hotels; Not our bed", "Rooms booked and ones to try", "small hotels; inns; weekends away / stays; breaks; travel", "Late breakfast?; Ask for the sea side; Dog biscuits",
    "inn stay | inn,hotel,room | inn;hotel;room;breakfast | The Curfew Inn; Pilot's Rest; Number Nine, Strand; The Drover's Halt | stay",
    "afternoon tea | tea,afternoon,scones | afternoon tea;scones;table;hotel | Tea in the orangery; Savoury tea for two; Bottomless scones | appt ticket"),
  topic("huts hills", "Mountain huts; Bunkhouses; High beds", "Beds and guides in the hills", "mountain huts; bunkhouses; hill walking guides / mountains; hiking; stays", "Sleeping bag liner; Coins for the meter; Map 34",
    "bunkhouse bed | bunkhouse,hut,bunk | bunkhouse;hut;bunk;mountain | Corrie Bothy; Skylark Bunkhouse; High Pass Hut; Shepherd's Shelf | stay",
    "guided hill day | guide,hill,walk | guide;hill;walk;ridge | Ridge with a rope; Winter skills, ice axe; Finding your way in the dark | ticket appt"),
  topic("sauna steam", "Sauna; Spa days; Hot then cold", "Slots and vouchers", "saunas; spa days; steam rooms / relaxing; treats; wellness", "Two towels; Flip-flops; Go on a Tuesday",
    "sauna slot | sauna,spa,steam | sauna;spa;steam;plunge pool | Steam and stone; Salt room, forty minutes; Twilight sauna; Mud and mint tea | appt ticket",
    "spa day | spa,pool,treatment | spa;pool;robe;treatment | Robes till four; Bring a friend, half day; Silent Sunday spa | ticket"),
  topic("tattoo skin", "Tattoos; Ink on me; Needles", "Sittings and sketches", "tattoos; tattoo studio; piercings / body; art; appointments", "No coffee before; Sketch from Osbert; Loose sleeves",
    "tattoo sitting | tattoo,ink | tattoo;studio;sitting;design | Swallow, left forearm; Cover-up, second sitting; Fine-line fern; Ankle touch-up | appt",
    "piercing | piercing,stud,ear | piercing;studio;ear;jewellery | Second lobe, gold stud; Helix, left; Swap to a hoop | appt"),
  topic("tailor thread", "Alterations; Tailor; Pins in", "Fittings and what is being taken in", "alterations; tailoring; fittings / clothes; repairs; errands", "Bring the shoes; Half an inch, no more; Collect by the 5th",
    "fitting | fitting,tailor,alteration | fitting;tailor;alterations;hem | Navy suit, first fitting; Hem and sleeves; Waistcoat, last look; Bridesmaid's bodice | appt",
    "shoe repair | shoe,sole,heel,cobbler | shoes;soles;heels;cobbler | Resole the brogues; Heel tips, black; Stretch the red ones | appt"),
  topic("windows house", "Window cleaner; Outside jobs; Streaky", "Who comes when", "window cleaning; gutter cleaning; outside jobs / house; upkeep; chores", "Leave the gate open; Tap is by the shed; Pay in cash?",
    "window cleaning | window,cleaning,gutter | window cleaning;gutters;ladder;round | Front and back, ladder; Gutters and fascias; Conservatory roof; Insides, once a year | appt",
    "pest visit | pest,wasp,mouse | pest;wasps;mice;visit | Wasps under the eaves; Mouse proofing; Moths in the wool chest | appt"),
  topic("wiring sockets", "Electrician; Wiring; Sparks", "Jobs for the electrician", "electrician; electrical work; car charger / house; jobs; safety", "Which breaker?; Loft light flickers; Photo of the board",
    "electrician visit | electrician,charger,electrical | electrician;charger;socket;wiring | Wall box for the car; New consumer unit; Outdoor socket; Smart meter fitting | appt",
    "alarm check | alarm,smoke,security | alarm;sensor;engineer;check | Smoke alarms, whole house; Keypad by the door; Yearly alarm check | appt"),
  topic("broadband wires", "Broadband; Internet; Buffering", "Engineers and router notes", "broadband; internet; router / home; admin; gadgets", "Password is on the fridge; Reboot first; Ask about the loft",
    "engineer visit | engineer,broadband,internet | engineer;broadband;fibre;router | Fibre to the door; Second line, upstairs; Router swap; Dead spot in the loft | appt",
    "television aerial visit | aerial,television,dish | aerial;television;dish;signal | Aerial back on its pole; Extra point, bedroom; Dish removal | appt"),
  topic("museum galleries", "Museums; Exhibitions; Quiet rooms", "What is on and until when", "museums; exhibitions; galleries / culture; outings; art", "Free first Thursdays; Leave bags at home; Shop for cards",
    "exhibition entry | exhibition,museum,gallery | exhibition;museum;gallery;entry | Maps That Lie; Silver of the Sea; Dinosaurs after Dark; A Century of Umbrellas | ticket",
    "museum tour | museum,tour,guide | museum;tour;curator;guide | Behind the stuffed whale; Conservators at work; Attics and basements | ticket appt"),
  topic("comedy laughs", "Comedy; Stand-up; Front row, never", "Nights booked and names to catch", "comedy; stand-up; comedy clubs / nights out; shows; friends", "Not the front row; Last train 23.10; Ask Tamar",
    "comedy night | comedy,stand-up,comedian | comedy;stand-up;club;comedian | Try-out Tuesday; Mildly Furious; Four Hecklers and a Mic; Late Laughs | ticket",
    "improv workshop | improv,comedy,workshop | improv;workshop;stage;games | Yes, And for the shy; Think on your feet; Scenes from a hat | ticket appt"),
  topic("ghosts tours", "Ghost walks; Spooky tours; Boo", "Walks after dark", "ghost walks; town tours; haunted places / outings; history; evenings", "Good shoes; Not for Nell; Torch",
    "ghost walk | ghost,walk,tour | ghost walk;tour;guide;legends | Crypt and Candle; Gallows to Graveyard; Whispering Tunnels; The Grey Nun's Round | ticket",
    "town tour | tour,town,guide | tour;guide;town;history | Smugglers' alleys; Street art on foot; Ten pubs, no pints | ticket appt"),
  topic("surfing waves", "Surfing; Boards; Salt in everything", "Lessons, boards and tides", "surfing; paddleboarding; surf lessons / sea; exercise; holidays", "Wax; Rinse the wetsuit; High water 14.20",
    "surf lesson | surf,paddle,lesson,kayak | surfing;lesson;board;wetsuit | First green wave; Paddleboards at slack tide; Foam boards for kids; Kayak to the caves | appt ticket",
    "surf camp | surf,camp,beach | surf;camp;beach;coach | Dawn patrol week; Women on waves; Stay and surf | stay ticket"),
  topic("languages speaking", "Languages; Welsh; Rolling my Rs", "Classes and homework", "language classes; Welsh; conversation practice / learning; evenings; people", "Ten verbs a day; Borrow the grammar; Pages 14 to 18",
    "language class | language,class,conversation | language;class;conversation;teacher | Welsh, second steps; Italian over coffee; Portuguese for travellers; Japanese from nothing | appt ticket",
    "language exam | exam,language,test | exam;language;speaking;level | Speaking test, B1; Placement chat; Mock paper with feedback | appt"),
  topic("hallhire rooms", "Hiring the hall; Room bookings; Who has the key", "Slots and who holds the key", "hall hire; meeting rooms; room bookings / community; admin; events", "Stack the chairs; Heating is on a timer; Key safe",
    "room hire | hall,room,hire | hall hire;room;slot;key | Main hall, afternoon slot; Side room and kitchen; Stage for rehearsals; Meeting room, ten chairs | appt",
    "market stall pitch | stall,pitch,market | stall;pitch;market;table | Corner pitch, under cover; Two tables by the door; Van pitch, back row | appt ticket"),
  topic("vanhire wheels", "Van hire; Hire desk; Mind the roof", "Vans and what they cost", "van hire; vehicle hire / transport; errands; tools", "Photo of every scratch; Fill it up; Licence and a bill",
    "van hire | van,hire,vehicle | van;hire;vehicle;deposit | Long wheelbase, one day; Luton with a tail lift; Nine-seater; Electric van for the weekend | appt",
    "tool hire | tool,hire,floor,scaffold | tool;hire;deposit;collection | Floor sander and edger; Scaffold tower, small; Carpet cleaner, overnight | appt"),
  topic("portraits studio", "Family photos; Portraits; Say cheese", "Sessions and prints", "family photos; portraits; photo sessions / memories; family; presents", "No stripes; Bring the old frame; Nan by the window",
    "photo session | photo,portrait,studio | photo;portrait;studio;photographer | Three generations; Grumpy teenagers welcome; Headshots, two looks; Golden hour by the pond | appt ticket",
    "print viewing | print,photo,album,viewing | prints;album;viewing;frames | Choose your twelve; Album proof, page by page; Frame corner consultation | appt"),
  topic("deliveries doorstep", "Big deliveries; Things coming; Is it here yet", "Slots and who is in", "deliveries; delivery slots; furniture delivery / house; shopping; waiting in", "Clear the hall; Neighbour at 14 can sign; Measure the stairs",
    "delivery slot | delivery,slot,crew | delivery;slot;crew;doorstep | Sofa, two-person lift; Fridge freezer, old one away; King mattress; Shed, kerbside only | appt",
    "assembly visit | assembly,furniture,fitter | assembly;fitter;wardrobe;furniture | Wardrobe, three doors; Bunk beds up; Desk and shelves | appt"),
];

export const TONGUES = [
  T("fr", "FR", "EUR", "Europe/Paris", "Montant|Somme totale|À verser pour le|N° de confirmation|Vous êtes inscrit|–|–|–|Séjour du|au|Entrée", `
musee | Musées; Expos | musées; expositions; billets de musée / culture; sorties | Gratuit le premier dimanche; Audioguide | entrée d'exposition | exposition,musée,visite | exposition;musée;galerie;visite | Les Cartes menteuses; L'Argent de la mer; Un siècle de parapluies | ticket
auberge | Week-ends; Petites auberges | auberges; chambres d'hôtes; week-ends / voyages; séjours | Petit déjeuner tard ?; Côté mer | chambre d'auberge | auberge,chambre,hôtel,séjour | auberge;chambre;nuits;petit déjeuner | Auberge du Couvre-feu; Le Repos du pilote; La Halte des bergers | stay
chauffage | Chauffage; Chaudière | chauffage; chaudière; entretien / maison; travaux | Purger les radiateurs; Clé de la cave | entretien de chaudière | chaudière,chauffage,entretien,ramon | chaudière;entretien;technicien;chauffage | Entretien annuel; Ramonage du salon; Thermostat à changer | appt`),
  T("de", "DE", "EUR", "Europe/Berlin", "Betrag|Endsumme|Zahlbar bis zum|Reservierungsnummer|Sie sind angemeldet|–|–|–|Aufenthalt vom|bis zum|Eintritt", `
museum | Museen; Ausstellungen | Museen; Ausstellungen; Museumskarten / Kultur; Ausflüge | Erster Sonntag frei; Audioguide | Ausstellungskarte | ausstellung,museum,führung | Ausstellung;Museum;Galerie;Eintritt | Karten, die lügen; Silber des Meeres; Hundert Jahre Regenschirm | ticket
gasthof | Kurzurlaub; Kleine Gasthöfe | Gasthöfe; Pensionen; Kurzurlaub / Reisen; Übernachtung | Spätes Frühstück?; Seeseite | Zimmer im Gasthof | gasthof,zimmer,hotel,pension,übernacht | Gasthof;Zimmer;Nächte;Frühstück | Gasthof Zur Sperrstunde; Lotsenruh; Hirtenrast | stay
heizung | Heizung; Kessel | Heizung; Heizungswartung; Schornsteinfeger / Haus; Handwerker | Heizkörper entlüften; Kellerschlüssel | Heizungswartung | heizung,wartung,schornstein,thermostat | Heizung;Wartung;Techniker;Kessel | Jährliche Wartung; Kamin im Wohnzimmer kehren; Thermostat tauschen | appt`),
  T("es", "ES", "EUR", "Europe/Madrid", "Importe|Suma total|Abonar hasta el|N.º de confirmación|Ya está apuntado|–|–|–|Estancia del|al|Acceso", `
museo | Museos; Exposiciones | museos; exposiciones; entradas de museo / cultura; salidas | Gratis el primer domingo; Audioguía | entrada de exposición | exposición,museo,visita | exposición;museo;galería;visita | Mapas que mienten; La plata del mar; Un siglo de paraguas | ticket
posada | Escapadas; Posadas | posadas; casas rurales; escapadas / viajes; alojamiento | ¿Desayuno tarde?; Lado del mar | habitación en posada | posada,habitación,hotel,alojamiento | posada;habitación;noches;desayuno | Posada del Toque; El Descanso del Piloto; La Majada Alta | stay
caldera | Caldera; Calefacción | calefacción; caldera; mantenimiento / casa; averías | Purgar radiadores; Llave del sótano | revisión de caldera | caldera,calefacción,chimenea,termostato | caldera;mantenimiento;técnico;calefacción | Mantenimiento anual; Deshollinar la chimenea; Cambio de termostato | appt`),
  T("it", "IT", "EUR", "Europe/Rome", "Importo|Somma totale|Da versare entro|Numero di prenotazione|Sei in lista|–|–|–|Soggiorno dal|al|Ingresso", `
museo | Musei; Mostre | musei; mostre; biglietti museo / cultura; gite | Gratis la prima domenica; Audioguida | ingresso alla mostra | mostra,museo,visita | mostra;museo;galleria;ingresso | Mappe bugiarde; L'argento del mare; Un secolo di ombrelli | ticket
locanda | Fine settimana; Locande | locande; piccoli alberghi; fine settimana / viaggi; soggiorni | Colazione tardi?; Lato mare | camera in locanda | locanda,camera,albergo,soggiorno | locanda;camera;notti;colazione | Locanda del Coprifuoco; Il Riposo del Pilota; La Sosta dei Pastori | stay
caldaia | Caldaia; Riscaldamento | caldaia; riscaldamento; manutenzione / casa; lavori | Sfiatare i termosifoni; Chiave della cantina | manutenzione caldaia | caldaia,manutenzione,camino,termostato | caldaia;manutenzione;tecnico;riscaldamento | Controllo annuale; Spazzare il camino; Cambio termostato | appt`),
  T("nl", "NL", "EUR", "Europe/Amsterdam", "Bedrag|Eindtotaal|Overmaken voor|Bevestigingsnummer|Je staat op de lijst|–|–|–|Verblijf van|tot en met|Toegang", `
museum | Musea; Tentoonstellingen | musea; tentoonstellingen; museumkaartjes / cultuur; dagjes uit | Eerste zondag gratis; Audiotour | toegang tentoonstelling | tentoonstelling,museum,rondleiding | tentoonstelling;museum;galerie;toegang | Kaarten die liegen; Zilver van de zee; Honderd jaar paraplu | ticket
herberg | Weekendje weg; Herbergen | herbergen; kleine hotels; weekendje weg / reizen; overnachten | Laat ontbijt?; Zeezijde | kamer in herberg | herberg,kamer,hotel,overnacht | herberg;kamer;nachten;ontbijt | Herberg De Avondklok; Loodsrust; De Hoge Schaapskooi | stay
verwarming | Verwarming; Ketel | verwarming; ketelonderhoud; schoorsteen / huis; klussen | Radiatoren ontluchten; Sleutel kelder | ketelonderhoud | ketel,verwarming,schoorsteen,thermostaat | ketel;onderhoud;monteur;verwarming | Jaarlijks onderhoud; Schoorsteen vegen, woonkamer; Thermostaat vervangen | appt`),
  T("pt", "PT", "EUR", "Europe/Lisbon", "Valor|Soma total|A liquidar até|N.º de confirmação|Já está na lista|–|–|–|Estadia de|a|Ingresso", `
museu | Museus; Exposições | museus; exposições; bilhetes de museu / cultura; passeios | Grátis no primeiro domingo; Audioguia | entrada na exposição | exposição,museu,visita | exposição;museu;galeria;visita | Mapas que mentem; A prata do mar; Um século de guarda-chuvas | ticket
estalagem | Escapadinhas; Estalagens | estalagens; pequenos hotéis; escapadinhas / viagens; estadias | Pequeno-almoço tarde?; Lado do mar | quarto na estalagem | estalagem,quarto,hotel,estadia | estalagem;quarto;noites;pequeno-almoço | Estalagem do Recolher; O Descanso do Piloto; A Paragem dos Pastores | stay
caldeira | Caldeira; Aquecimento | caldeira; aquecimento; manutenção / casa; obras | Purgar radiadores; Chave da cave | manutenção da caldeira | caldeira,manutenção,chaminé,termóstato | caldeira;manutenção;técnico;aquecimento | Manutenção anual; Limpeza da chaminé; Troca do termóstato | appt`),
  T("sv", "SE", "SEK", "Europe/Stockholm", "Belopp|Slutsumma|Betalas till och med|Bekräftelsenummer|Du står på listan|–|–|–|Vistelse från|till och med|Entré", `
museum | Museer; Utställningar | museer; utställningar; museibiljetter / kultur; utflykter | Fritt första söndagen; Audioguide | utställningsbiljett | utställning,museum,visning | utställning;museum;galleri;entré | Kartor som ljuger; Havets silver; Hundra år av paraplyer | ticket
vardshus | Weekendresor; Värdshus | värdshus; små hotell; weekendresor / resor; boende | Sen frukost?; Sjösidan | rum på värdshus | värdshus,rum,hotell,boende | värdshus;rum;nätter;frukost | Värdshuset Klockan Tio; Lotsens Vila; Fäbodens Härd | stay
varme | Värme; Pannan | värme; pannservice; sotning / hus; underhåll | Lufta elementen; Källarnyckel | pannservice | pann,värme,sot,termostat | panna;service;tekniker;värme | Årlig pannservice; Sota kakelugnen; Byta termostat | appt`),
  T("pl", "PL", "PLN", "Europe/Warsaw", "Kwota|Łącznie|Zapłata do dnia|Numer potwierdzenia|Jesteś na liście|–|–|–|Pobyt od|do|Wstęp", `
muzeum | Muzea; Wystawy | muzea; wystawy; bilety do muzeum / kultura; wycieczki | Pierwsza niedziela gratis; Audioprzewodnik | bilet na wystawę | wystaw,muzeum,zwiedzanie | wystawa;muzeum;galeria;wstęp | Mapy, które kłamią; Srebro morza; Sto lat parasola | ticket
zajazd | Wypady; Zajazdy | zajazdy; małe hotele; wypady weekendowe / podróże; noclegi | Późne śniadanie?; Od strony morza | pokój w zajeździe | zajazd,pokój,hotel,nocleg,pobyt | zajazd;pokój;noce;śniadanie | Zajazd Pod Dzwonkiem; Spokój Pilota; Pasterska Izba | stay
ogrzewanie | Ogrzewanie; Piec | ogrzewanie; przegląd pieca; kominiarz / dom; naprawy | Odpowietrzyć grzejniki; Klucz do piwnicy | przegląd pieca | piec,przegląd,komin,termostat | piec;przegląd;serwisant;ogrzewanie | Coroczny przegląd; Czyszczenie komina, salon; Wymiana termostatu | appt`),
  T("da", "DK", "DKK", "Europe/Copenhagen", "Beløb|Slutsum|Betales senest den|Reservationsnummer|Du er på listen|–|–|–|Ophold fra|til og med|Adgang", `
museum | Museer; Udstillinger | museer; udstillinger; museumsbilletter / kultur; ture | Gratis første søndag; Audioguide | udstillingsbillet | udstilling,museum,rundvisning | udstilling;museum;galleri;adgang | Kort der lyver; Havets sølv; Hundrede år med paraplyer | ticket
kro | Weekendture; Kroer | kroer; små hoteller; weekendture / rejser; overnatning | Sen morgenmad?; Havsiden | værelse på kro | kro,værelse,hotel,overnat,ophold | kro;værelse;nætter;morgenmad | Aftenklokkens Kro; Lodsens Hvile; Hyrdens Hylde | stay
varme | Varme; Fyret | varme; fyrservice; skorstensfejer / hus; håndværkere | Udluft radiatorerne; Kældernøgle | fyrservice | fyr,varme,skorsten,termostat | fyr;service;tekniker;varme | Årligt fyrservice; Skorstenen i stuen; Ny termostat | appt`),
  T("tr", "TR", "TRY", "Europe/Istanbul", "Ücret|Genel toplam|Ödenecek son tarih|Rezervasyon numarası|Listemizdesiniz|–|–|–|Konaklama:|–|Giriş", `
muze | Müzeler; Sergiler | müzeler; sergiler; müze biletleri / kültür; geziler | İlk pazar ücretsiz; Sesli rehber | sergi girişi | sergi,müze,gezi | sergi;müze;galeri;giriş | Yalancı Haritalar; Denizin Gümüşü; Şemsiyenin Yüzyılı | ticket
han | Hafta sonu kaçamağı; Hanlar | hanlar; küçük oteller; hafta sonu kaçamağı / seyahat; konaklama | Geç kahvaltı?; Deniz tarafı | han odası | han,oda,otel,konaklama | han;oda;gece;kahvaltı | Son Çan Hanı; Kılavuz Kaptan Evi; Çoban Durağı | stay
kombi | Kombi; Isıtma | kombi; ısıtma; kombi bakımı / ev; tamirat | Peteklerin havasını al; Bodrum anahtarı | kombi bakımı | kombi,bakım,baca,termostat | kombi;bakım;teknisyen;ısıtma | Yıllık kombi bakımı; Salon bacası temizliği; Termostat değişimi | appt`),
  T("cs", "CZ", "CZK", "Europe/Prague", "Částka|Konečný součet|Uhraďte do|Číslo potvrzení|Jste na seznamu|–|–|–|Pobyt od|do|Vstup", `
muzeum | Muzea; Výstavy | muzea; výstavy; vstupenky do muzea / kultura; výlety | První neděle zdarma; Audioprůvodce | vstupenka na výstavu | výstav,muze,prohlídk | výstava;muzeum;galerie;vstup | Mapy, které lžou; Stříbro moře; Sto let deštníku | ticket
hostinec | Víkendy pryč; Hostince | hostince; malé hotely; víkendové pobyty / cestování; ubytování | Pozdní snídaně?; K moři | pokoj v hostinci | hostinec,pokoj,hotel,pobyt,ubytov | hostinec;pokoj;noci;snídaně | Hostinec U Večerky; Lodivodův klid; Pastýřská chata | stay
kotel | Kotel; Topení | topení; servis kotle; kominík / dům; opravy | Odvzdušnit radiátory; Klíč od sklepa | servis kotle | kotl,kotel,servis,komín,termostat | kotel;servis;technik;topení | Roční servis kotle; Vymetení komína; Výměna termostatu | appt`),
];

export const EVERYDAY = [
  { name: "Corner shop", type: "grocery", items: ["Chickpeas", "Bin bags", "Couscous", "Limes"] }, { name: "This week", type: "todo", items: ["Bleed the radiators", "Post Tamar's parcel", "Sew on the button"] },
  { name: "Alarm codes", items: ["Shed", "Allotment gate"] }, { name: "Names for the car", items: ["Doris", "Sir Clunk"] }, { name: "Next door", items: ["Wendell feeds the fish"] },
  { name: "Below the bunk", items: ["Fan heater", "Sledge"] }, { name: "Words Nell invented", items: ["Splonk", "Grizzlement"] }, { name: "People to thank", items: ["The Applegarths", "Aunt Cressida"] },
  { name: "On loan", items: ["Drill: Wendell", "Tent: the Applegarths"] }, { name: "Overheard", items: ["It's not a pond, it's a mood"] }, { name: "Bin nights", items: ["Brown one, first Thursday"] }, { name: "Paint colours", items: ["Hall: Wet Pebble"] },
];
export const OPAQUE = ["Doodah", "K+R", "🐌", "Sundry-ish", "Half past", "zzz", "Jar 3", "Project Radish", "Heap", "Badger", "🌵🌵", "Cubby", "For Wendell", "Uh-huh", "Later, maybe"];

// ── what a notice says in the other languages ──
/** By language: the usual label of a code and a stranger one; the code inside a sentence; a booking called off, plainly and in
 *  everyday words; a booking moved, the same two ways ("{new}" is the new date); the sender and the sent date of a message; then a
 *  phone number, a price paid back, a customer number and a voucher. */
export const SAID = Object.fromEntries(`
fr | N° de confirmation | À donner à l'accueil | Pour nous écrire, indiquez {ref} dans l'objet. | Cette réservation est annulée. | Nous fermons boutique et ne pourrons pas vous recevoir. Vous n'avez plus rien à faire. | Votre réservation est reportée au {new}. | Finalement nous vous attendons le {new}, la salle était déjà prise. | De la part de | Envoyé le | Une question ? {phone} | Nous vous rendons {price} | N° client {customer} | Code cadeau {voucher}, -10 %
de | Reservierungsnummer | Am Eingang nennen | Wenn Sie uns schreiben, setzen Sie {ref} in den Betreff. | Diese Buchung ist storniert. | Wir schließen für immer und können Sie nicht mehr empfangen. Sie müssen nichts weiter tun. | Ihre Buchung ist auf {new} umgebucht. | Der Saal war doppelt belegt, wir erwarten Sie jetzt am {new}. | Absender | Gesendet am | Fragen? {phone} | {price} bekommen Sie zurück | Kundennummer {customer} | Gutschein {voucher}, 10 % Rabatt
es | N.º de confirmación | Diga esto en la puerta | Si nos escribe, ponga {ref} en el asunto. | Esta reserva está cancelada. | Cerramos para siempre y ya no podremos recibirle. No tiene que hacer nada más. | Su reserva se ha aplazado al {new}. | La sala estaba ocupada, así que le esperamos el {new}. | De parte de | Enviado el | ¿Dudas? {phone} | Le devolvemos {price} | N.º de cliente {customer} | Vale {voucher}, 10 % menos
it | Numero di prenotazione | Da dire all'ingresso | Se ci scrivi, metti {ref} nell'oggetto. | Questa prenotazione è annullata. | Chiudiamo per sempre e non potremo più accoglierti. Non devi fare altro. | La tua prenotazione è rinviata al {new}. | La sala era già occupata, quindi ti aspettiamo il {new}. | Da parte di | Inviato il | Domande? {phone} | Ti rendiamo {price} | Codice cliente {customer} | Buono {voucher}, 10% in meno
nl | Bevestigingsnummer | Noem dit bij de deur | Zet {ref} in het onderwerp als je ons schrijft. | Deze reservering is geannuleerd. | We sluiten voorgoed en kunnen je niet meer ontvangen. Je hoeft verder niets te doen. | Je reservering is verplaatst naar {new}. | De zaal was dubbel bezet, dus we zien je nu op {new}. | Bericht van | Verstuurd op | Vragen? {phone} | Je krijgt {price} terug | Klantnummer {customer} | Tegoedbon {voucher}, 10% korting
pt | N.º de confirmação | Diga isto à entrada | Se nos escrever, ponha {ref} no assunto. | Esta reserva foi cancelada. | Vamos fechar de vez e já não o podemos receber. Não precisa de fazer mais nada. | Remarcámos a sua reserva para {new}. | A sala estava ocupada, por isso esperamos por si em {new}. | Da parte de | Enviado em | Dúvidas? {phone} | Devolvemos-lhe {price} | N.º de cliente {customer} | Vale {voucher}, menos 10%
sv | Bekräftelsenummer | Säg detta i dörren | Skriv {ref} i ämnesraden om du hör av dig. | Den här bokningen är avbokad. | Vi stänger för gott och kan inte ta emot dig. Du behöver inte göra något mer. | Din bokning är ombokad till {new}. | Salen var dubbelbokad, så vi ses {new} i stället. | Meddelande från | Skickat | Frågor? {phone} | Du får tillbaka {price} | Kundnummer {customer} | Presentkod {voucher}, 10 % rabatt
pl | Numer potwierdzenia | Podaj przy wejściu | Pisząc do nas, wpisz {ref} w temacie. | Ta rezerwacja została anulowana. | Zamykamy na dobre i nie będziemy mogli Cię przyjąć. Nic więcej nie musisz robić. | Twoja rezerwacja została przeniesiona na {new}. | Sala była zajęta, więc czekamy na Ciebie {new}. | Wiadomość od | Wysłano | Pytania? {phone} | Zwracamy {price} | Numer klienta {customer} | Bon {voucher}, 10% taniej
da | Reservationsnummer | Sig dette ved døren | Skriv {ref} i emnefeltet, hvis du skriver til os. | Denne reservation er annulleret. | Vi lukker for altid og kan ikke tage imod dig. Du skal ikke gøre mere. | Din reservation er flyttet til {new}. | Salen var optaget, så vi venter dig nu {new}. | Besked fra | Sendt | Spørgsmål? {phone} | Du får {price} tilbage | Kundenummer {customer} | Gavekode {voucher}, 10 % rabat
tr | Rezervasyon numarası | Kapıda bunu söyleyin | Bize yazarken konu satırına {ref} yazın. | Bu rezervasyon iptal edildi. | Temelli kapanıyoruz, sizi ağırlayamayacağız. Başka bir şey yapmanıza gerek yok. | Rezervasyonunuz {new} tarihine alındı. | Salon doluymuş, sizi artık {new} günü bekliyoruz. | Gönderen | Gönderildi | Sorunuz mu var? {phone} | {price} size geri ödenecek | Müşteri numarası {customer} | Hediye kodu {voucher}, %10 indirim
cs | Číslo potvrzení | Řekněte u vchodu | Když nám budete psát, dejte {ref} do předmětu. | Tato rezervace je zrušena. | Zavíráme nadobro a nemůžeme vás přijmout. Nic dalšího dělat nemusíte. | Vaše rezervace je přeložena na {new}. | Sál byl obsazený, takže vás čekáme {new}. | Zpráva od | Odesláno | Dotazy? {phone} | Vracíme vám {price} | Číslo zákazníka {customer} | Poukaz {voucher}, sleva 10 %`
  .trim().split("\n").map((l) => { const [language, ...x] = l.split(" | "); return [language, Object.fromEntries("label odd inside off offEveryday moved movedEveryday from sent phone price customer voucher".split(" ").map((k, i) => [k, x[i]]))]; }));
