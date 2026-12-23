// What the scenarios of seed thousand-2 are about: none of these topics, names or things is in topics.mjs or tongues.mjs, whose
// format this keeps. Written from the kinds of difficulty the first thousand showed, not from the items that failed.
import { T } from "./tongues.mjs";
import { topic } from "./topics.mjs";

export const TOPICS = [
  topic("pottery clay", "Pottery; Ceramics; Mud pies", "Classes, clay and the kiln", "pottery; pottery classes; ceramics; clay / crafts; classes; hobbies", "Trim the blue bowls; Book the kiln; New sponge",
    "pottery class | pottery,ceramic,clay,class | pottery;clay;wheel;class;ceramics | Throwing on the wheel, week 3; Raku firing day; Handles and spouts; Glaze testing night | event appt form",
    "pottery tool | pottery,clay,tool,glaze | pottery;clay;glaze;kiln;tool | Loop turning set; Celadon glaze, 1 kg; Banding wheel 22 cm; Stoneware clay, grey | product listing"),
  topic("choir voices", "Choir; Singing; Low notes", "Rehearsals and music to learn", "choir; singing; choir rehearsals; music / music; clubs; events", "Learn the alto line; Black folder; Lift with Marnie",
    "choir rehearsal | choir,singing,rehearsal | choir;singing;rehearsal;concert;voices | Rehearsal: Fauré and friends; Come and sing Vivaldi; Carols by the lock; Sectional, altos | event notice chat",
    "sheet music | sheet music,score,choir,song | sheet music;score;choir;singing | Requiem vocal score; Six sea songs, SATB; Gloria, alto part; Evening rounds book | product quote"),
  topic("railway models", "Model railway; Train set; Platform 0", "Track, stock and exhibitions", "model railway; model trains; train layout; railway modelling / hobbies; collecting; shopping", "Ballast the siding; Fix the points; Paint for the goods shed",
    "model railway part | model railway,locomotive,track,wagon | model railway;track;locomotive;gauge;rolling stock | Curved points, OO; Brake van, weathered; Tank engine 0-6-0; Signal box kit | product listing quote",
    "model railway show | model railway,exhibition,show | model railway;exhibition;layouts;show | Festival of small trains; N gauge open day; Layouts and swaps | event ticket"),
  topic("darkroom pictures rare", "Darkroom; Film photography; Silver and stop", "Film, paper and chemistry", "film photography; darkroom; photography; developing film / art; hobbies; shopping", "Mix fresh fixer; Label the negatives; Red bulb",
    "photographic film | film,photograph,darkroom,paper | film photography;35 mm film;darkroom;developing | Black and white 400, ten rolls; Fibre paper 8x10; Developing tank, two reels; Rapid fixer 1 L | product receipt",
    "darkroom session | darkroom,photograph,session,print | darkroom;printing;photography;session | Printing from negatives; Pinhole camera day; Lith print evening | appt event"),
  topic("foraging outdoors", "Foraging; Mushrooms; Hedge larder", "What grows where and when", "foraging; mushrooms; wild food; foraging walks / nature; food; outdoors", "Never the red ones; Bags for sloes; Ask about the wood",
    "foraging walk | foraging,mushroom,walk,wild food | foraging;mushrooms;walk;wild food | Autumn mushroom walk; Seaweed at low tide; Hedgerow in a jar | event ticket notice",
    "foraging note | foraging,mushroom,berry,wild | foraging;mushrooms;berries;wild food | Chanterelle spot; Sloes by the mast; Elder, second flush | log note"),
  topic("fencing blades rare", "Fencing; Fencing club; En garde", "Bouts, kit and grading", "fencing; fencing club; fencing kit; swords / sport; clubs; fitness", "New glove, left; Mend the lamé; Club fee",
    "fencing lesson | fencing,foil,épée,sabre,lesson | fencing;lesson;foil;sabre;club | Foil, intermediate; Sabre taster; Junior épée open | event appt form",
    "fencing kit | fencing,mask,foil,sabre | fencing;mask;foil;kit;blade | Mask, 1600 N; Foil blade no. 5; Body cord, two pin | product quote"),
  topic("typewriters office rare", "Typewriters; Typewriter repairs; Clack", "Machines, ribbons and repairs", "typewriters; typewriter repair; vintage machines / collecting; repairs; hobbies", "Ribbon for the portable; The sticky E; Case hinge",
    "typewriter | typewriter,ribbon,platen | typewriter;portable;ribbon;keys;vintage | Portable in seafoam green; Ribbon, black and red; Platen, recovered; Desk model, wide carriage | listing product",
    "typewriter repair | typewriter,repair,service | typewriter;repair;service;estimate | Escapement clean; New drawband fitted; Full strip and oil | quote appt"),
  topic("turning wood rare", "Woodturning; Lathe; Shavings", "Blanks, chisels and club nights", "woodturning; lathe; turning wood; woodwork / crafts; tools; hobbies", "Seal the yew; Sharpen the skew; Bowl for Aunt Fen",
    "woodturning blank | wood,blank,lathe,turning | woodturning;blank;lathe;timber;bowl | Spalted beech, 10 inch; Laburnum pen blanks; Olive wood offcuts | product listing",
    "woodturning course | woodturning,lathe,course,turning | woodturning;course;lathe;bowl | First bowl in a day; Hollow forms, two evenings; Skew chisel clinic | event appt"),
  topic("chickens yard", "Chickens; The hens; Egg department", "Feed, coop and vaccinations", "chickens; hens; chicken keeping; coop / animals; garden; shopping", "Fix the pop door; Oyster shell; Who is broody",
    "chicken feed | chicken,hen,poultry,feed | chickens;hens;feed;poultry | Layers pellets 20 kg; Mixed corn, half sack; Grit, large tub | product receipt quote",
    "chicken coop | chicken,hen,coop,poultry | chickens;coop;hens;henhouse | Coop for six, larch; Automatic pop door; Three point of lay hens | listing product"),
  topic("glass windows", "Stained glass; Glass studio; Lead lines", "Panels, lead and lessons", "stained glass; glass work; leaded windows; glass classes / crafts; classes; shopping", "More flux; Measure the hall light; Cartoon for the heron",
    "stained glass sheet | glass,lead,stained glass | stained glass;glass sheet;lead came;colour | Streaky amber, A3; Lead came, 6 mm; Cathedral green offcuts | product quote",
    "stained glass lesson | stained glass,lesson,class | stained glass;lesson;copper foil;leaded | Copper foil lampshade; Leaded panel weekend; Painting on glass | event form"),
  topic("falconry birds", "Falconry; Birds of prey; Talons", "Flying days and kit", "falconry; birds of prey; hawks; owls / nature; days out; experiences", "Glove size; Ask about the kestrel; Boots",
    "falconry day | falconry,hawk,owl,bird of prey | falconry;hawk;owl;experience day | Hawk walk for two; Morning with owls; Fly a falcon | ticket event",
    "falconry glove | falconry,glove,hawk | falconry;glove;hawk;kit | Buckskin glove, left hand; Swivel and leash; Brass bells, pair | product listing"),
  topic("rollers rink", "Roller skating; Skates; Eight wheels", "Rink nights and wheels", "roller skating; skates; roller derby; rink / sport; fitness; nights out", "Toe stops; Wrist guards; Lights for the park",
    "roller skating session | roller,skate,rink,derby | roller skating;rink;session;derby | Roller disco, over 25s; Derby fresh meat night; Learn to skate backwards | event ticket form",
    "roller skates | roller,skate,wheels | roller skates;wheels;bearings;kit | Quad skates, plum; Outdoor wheels 78A; Bearings, set of 16 | product listing"),
  topic("curling ice rare", "Curling; Ice rink; Sweep!", "League ends and kit", "curling; curling club; ice rink; bonspiel / sport; clubs; fixtures", "Slider for the left shoe; Swap with Hamish; Club tie",
    "curling match | curling,bonspiel,ice,match | curling;match;league;ice;bonspiel | Winter league, rink 4; Mixed bonspiel; Come and try curling | event notice chat",
    "curling broom | curling,broom,brush | curling;broom;brush;kit | Carbon broom, light; Brush head, two; Gripper, size 9 | product quote"),
  topic("puppets stage", "Puppets; Puppet theatre; Strings attached", "Shows, booth and making", "puppets; puppet shows; puppet making; marionettes / theatre; crafts; children", "Repaint the crocodile; Booth curtain; Glue for hinges",
    "puppet show | puppet,marionette,show | puppets;show;marionette;theatre | The Tailor's Three Mice; Shadow puppets after dark; Crocodile Tuesday | event ticket",
    "puppet | puppet,marionette,string | puppet;marionette;strings;making | Carved fox, eleven strings; Glove puppet pattern; Control bar, oak | product listing"),
  // Kinds of thing most people keep somewhere.
  topic("knitting yarn", "Knitting; Yarn; Frogged again", "Yarn, patterns and what is on the needles", "knitting; yarn; knitting patterns; wool / crafts; hobbies; shopping", "Block the shawl; Stitch markers; Sleeve two",
    "knitting yarn | yarn,wool,knitting | knitting;yarn;wool;needles;pattern | Merino 4 ply, rust; Sock yarn, speckled; Aran, ten balls | product receipt",
    "knitting pattern | knitting,pattern,cardigan,sock | knitting;pattern;cardigan;socks | Fisherman's rib cardigan; Toe-up socks; Lace edge shawl | care note product"),
  topic("birds birds", "Birdwatching; Birds; Little brown jobs", "Sightings, reserves and kit", "birdwatching; birds; bird sightings; nature reserves / nature; days out; outdoors", "Fill the feeder; Tide times for the hide; New notebook",
    "bird sighting | bird,sighting,owl,goose | birdwatching;birds;sighting;reserve | Short-eared owl, east bank; Waxwings, twelve; Brent geese count | log note",
    "birdwatching walk | bird,walk,reserve | birdwatching;walk;reserve;birds | Dawn chorus walk; Waders at high tide; Beginners at the hide | event notice"),
  topic("chess board", "Chess; Chess club; Knight moves", "Matches, puzzles and clocks", "chess; chess club; chess tournaments; chess puzzles / games; clubs; learning", "Learn the Caro-Kann; Batteries for the clock; Board for Lev",
    "chess tournament | chess,tournament,match | chess;tournament;club;match | Rapidplay, five rounds; Evening league v Marsh End; Simultaneous with a master | event form",
    "chess set | chess,set,board,clock | chess;board;pieces;clock | Boxwood pieces, weighted; Folding board, walnut; Digital chess clock | product listing"),
  topic("horses stable", "Riding; Horses; Hoof and mouth", "Lessons, farrier and tack", "horse riding; riding lessons; horses; stables / animals; sport; lessons", "Carrots; Farrier in six weeks; New girth",
    "riding lesson | riding,horse,lesson,hack | horse riding;lesson;stables;hack | Beginner hack, one hour; Jumping lesson, small group; Lunge lesson | appt event",
    "horse tack | horse,saddle,bridle,tack,rug | horse;tack;bridle;saddle;rug | Bridle, cob size; Turnout rug 6 ft 3; Stirrup leathers | product listing"),
  topic("salon looks", "Hair and beauty; Salon; Big hair", "Appointments and products", "hair appointments; hairdresser; beauty; salon / appointments; self-care; shopping", "Photo of the fringe; Colour: 6.1; Ask for Noor",
    "hair appointment | hair,cut,colour,salon,barber | hairdresser;hair;salon;appointment;cut | Cut and blow dry; Half head of highlights; Beard trim and hot towel | appt",
    "hair product | hair,shampoo,conditioner | hair;shampoo;conditioner;salon | Curl cream 250 ml; Violet shampoo; Boar bristle brush | product receipt"),
  topic("lodge stage", "Theatre; Plays; Curtain up", "Plays to see", "theatre; plays; theatre tickets; shows / nights out; culture; events", "Interval drinks; Ask Rosalind; Matinée?",
    "play | theatre,play,stage,musical | theatre;play;stage;tickets | The Ferryman's Daughter; Seven Doors to Leith; A Winter Farce | event ticket chat",
    "drama workshop | drama,acting,workshop,theatre | drama;acting;workshop;theatre | Improvise!, four Mondays; Stage fighting for beginners; Voice and breath | event form"),
  topic("insure cover", "Insurance; Policies; Just in case", "Renewals and policy papers", "insurance; insurance policies; renewals; home insurance / money; paperwork; bills", "Photos of the loft; Compare in March; No-claims letter",
    "insurance policy | insurance,policy,renewal,cover,premium | insurance;policy;renewal;premium | Home and contents; Travel, annual, two adults; Boiler and drains cover | bill quote",
    "insurance letter | insurance,policy,claim | insurance;claim;policy;letter | Claim for the greenhouse; Change of address; No-claims proof | letter"),
  topic("moving house", "Moving house; The move; Boxes boxes", "Removers, keys and meter readings", "moving house; house move; removals; packing / home; admin; tasks", "Meter photos; Redirect the post; Tea in the last box",
    "removal quote | removal,moving,van,storage | moving house;removals;van;storage;quote | Two-bed move, two men; Storage unit, 50 sq ft; Piano, one flight | quote appt",
    "packing boxes | packing,box,tape,moving | packing;boxes;tape;moving house | Double wall boxes, 20; Wardrobe boxes, 3; Paper tape, six rolls | product listing"),
  topic("wedding party", "Wedding; Our wedding; The big do", "Suppliers and dates", "wedding; wedding planning; wedding suppliers; wedding guests / events; family; planning", "Aunt Biddy: no nuts; Rings by May; Song for the aisle",
    "wedding supplier | wedding,cake,flowers,band,dress | wedding;cake;flowers;supplier;booking | Three-tier lemon cake; Buttonholes and posies; Dress fitting, first | appt quote",
    "wedding stationery | wedding,invitation,stationery,cards | wedding;invitations;cards;stationery | Invitations, set of 60; Place cards, linen; Order of service | product quote"),
  topic("driving wheels", "Driving lessons; Learning to drive; L plates", "Lessons and tests", "driving lessons; learning to drive; driving test; theory test / learning; transport; appointments", "Mirror, signal; Roundabouts!; Provisional: top drawer",
    "driving lesson | driving,lesson,test,theory | driving lesson;instructor;driving test;learner | Two-hour lesson, motorways; Mock test with Glen; Theory test, morning | appt",
    "driving book | driving,theory,highway,learner | driving;theory;book;learner | Hazard perception workbook; Magnetic L plates; Signs and markings cards | product"),
];

export const TONGUES = [
  T("fr", "FR", "EUR", "Europe/Paris", "Tarif|Montant dû|Date limite|N° de réservation|Votre réservation est confirmée|Votre créneau a changé|Désormais|Votre réservation a été annulée|À partir du|jusqu'au|Places", `
theatre | Théâtre; Sorties | théâtre; pièces de théâtre; billets de théâtre / sorties; culture | Demander à Solène; Vestiaire | pièce de théâtre | théâtre,pièce,spectacle | théâtre;pièce;scène;places | Le Passeur du soir; Sept portes; Farce d'hiver | event ticket
coiffure | Coiffeur; Beauté | coiffeur; rendez-vous coiffeur; beauté / rendez-vous; soins | Photo de la frange; Noor le jeudi | rendez-vous coiffeur | coiff,coupe,couleur | coiffeur;coupe;couleur;salon | Coupe et brushing; Balayage; Taille de barbe | appt
tricot | Tricot; Laine | tricot; laine; modèles de tricot / loisirs; achats | Bloquer le châle; Aiguilles 4 mm | laine à tricoter | laine,tricot,pelote | laine;tricot;pelotes;aiguilles | Mérinos rouille; Laine à chaussettes; Coton d'été, dix pelotes | product
assurance | Assurances; Contrats | assurance; assurances; contrats; assurance habitation / papiers; argent | Photos du grenier; Comparer en mars | assurance | assurance,contrat,cotisation | assurance;contrat;cotisation;échéance | Habitation; Voyage, un an; Chaudière | bill`),
  T("de", "DE", "EUR", "Europe/Berlin", "Kosten|Gesamtbetrag|Zahlbar bis|Buchungsnummer|Ihre Buchung ist bestätigt|Ihre Buchung wurde geändert|Jetzt am|Ihre Buchung wurde storniert|Ab|bis|Eintritt", `
theater | Theater; Bühne | Theater; Theaterkarten; Theaterstücke / Kultur; Ausgehen | Garderobe; Rosalinde fragen | Theaterstück | theater,stück,bühne,schauspiel | Theater;Stück;Bühne;Karten | Der Fährmann; Sieben Türen; Winterposse | event ticket
friseur | Friseur; Haare | Friseur; Friseurtermine; Haare / Termine; Pflege | Foto vom Pony; Farbe 6.1 | Friseurtermin | friseur,haar,schnitt,bart | Friseur;Haare;Schnitt;Salon | Schneiden und Föhnen; Strähnen, halber Kopf; Bart trimmen | appt
stricken | Stricken; Wolle | Stricken; Wolle; Strickmuster / Handarbeit; Einkaufen | Tuch spannen; Maschenmarkierer | Strickwolle | wolle,strick,garn | Wolle;Stricken;Garn;Nadeln | Merino in Rost; Sockenwolle, bunt; Baumwollgarn, zehn Knäuel | product
versicherung | Versicherungen; Verträge | Versicherungen; Versicherung; Verträge / Unterlagen; Geld | Dachboden fotografieren; Im März vergleichen | Versicherung | versicherung,beitrag,police | Versicherung;Beitrag;Police;fällig | Hausrat; Reise, ein Jahr; Haftpflicht | bill`),
  T("es", "ES", "EUR", "Europe/Madrid", "Importe|Total a pagar|Pagar antes del|N.º de reserva|Su reserva está confirmada|Su reserva ha sido modificada|Ahora es|Su reserva ha sido cancelada|Desde el|hasta el|Localidades", `
teatro | Teatro; Obras | teatro; entradas de teatro; obras de teatro / cultura; salir | Preguntar a Rosalía; Guardarropa | obra de teatro | teatro,obra,función | teatro;obra;escena;entradas | El barquero; Siete puertas; Farsa de invierno | event ticket
peluqueria | Peluquería; Pelo | peluquería; citas de peluquería; belleza / citas; cuidado personal | Foto del flequillo; Color 6.1 | cita de peluquería | peluquer,corte,mechas,barba | peluquería;corte;color;cita | Corte y secado; Mechas; Arreglo de barba | appt
punto | Punto; Lanas | hacer punto; lana; patrones de punto / manualidades; compras | Bloquear el chal; Agujas de 4 mm | lana para tejer | lana,punto,ovillo,tejer | lana;punto;ovillos;agujas | Merino color teja; Lana para calcetines; Algodón, diez ovillos | product
seguros | Seguros; Pólizas | seguros; pólizas; seguro del hogar / papeles; dinero | Fotos del trastero; Comparar en marzo | seguro | seguro,póliza,prima | seguro;póliza;prima;vencimiento | Hogar; Viaje, un año; Caldera | bill`),
  T("it", "IT", "EUR", "Europe/Rome", "Costo|Importo totale|Da pagare entro il|N. prenotazione|La prenotazione è confermata|La prenotazione è stata modificata|Adesso il|La prenotazione è stata cancellata|A partire dal|fino al|Ingresso", `
teatro | Teatro; Spettacoli | teatro; biglietti teatro; spettacoli / cultura; uscite | Chiedere a Rosalba; Guardaroba | spettacolo teatrale | teatro,teatral,spettacolo,commedia | teatro;spettacolo;palco;biglietti | Il traghettatore; Sette porte; Farsa d'inverno | event ticket
parrucchiere | Parrucchiere; Capelli | parrucchiere; capelli; appuntamenti parrucchiere / appuntamenti; cura di sé | Foto della frangia; Colore 6.1 | appuntamento dal parrucchiere | parrucchier,taglio,piega,barba | parrucchiere;taglio;colore;capelli | Taglio e piega; Colpi di sole; Barba e panno caldo | appt
maglia | Maglia; Lana | lavoro a maglia; lana; schemi a maglia / hobby; acquisti | Bloccare lo scialle; Ferri 4 mm | lana da maglia | lana,maglia,gomitol | lana;maglia;gomitoli;ferri | Merino ruggine; Lana per calze; Cotone, dieci gomitoli | product
assicurazioni | Assicurazioni; Polizze | assicurazioni; polizze; assicurazione casa / documenti; soldi | Foto della soffitta; Confrontare a marzo | assicurazione | assicurazion,polizza,premio | assicurazione;polizza;premio;scadenza | Casa; Viaggio, un anno; Caldaia | bill`),
  T("nl", "NL", "EUR", "Europe/Amsterdam", "Kosten|Te betalen|Uiterlijk|Reserveringsnummer|Je reservering is bevestigd|Je reservering is gewijzigd|Nu op|Je reservering is geannuleerd|Vanaf|tot en met|Toegang", `
theater | Theater; Voorstellingen | theater; theaterkaartjes; toneel / uitgaan; cultuur | Garderobe; Vraag Roos | toneelstuk | theater,toneel,voorstelling | theater;toneel;voorstelling;kaartjes | De veerman; Zeven deuren; Winterklucht | event ticket
kapper | Kapper; Haar | kapper; kappersafspraken; haar / afspraken; verzorging | Foto van de pony; Kleur 6.1 | kappersafspraak | kapper,knippen,haar,baard | kapper;knippen;kleuren;salon | Knippen en föhnen; Highlights; Baard bijwerken | appt
breien | Breien; Wol | breien; wol; breipatronen / hobby; winkelen | Sjaal opspannen; Naalden 4 mm | breiwol | wol,brei,garen | wol;breien;garen;naalden | Merino, roest; Sokkenwol; Katoen, tien bollen | product
verzekering | Verzekeringen; Polissen | verzekeringen; verzekering; polissen / papieren; geld | Foto's van zolder; Vergelijken in maart | verzekering | verzekering,premie,polis | verzekering;premie;polis;betalen | Inboedel; Reis, een jaar; Aansprakelijkheid | bill`),
  T("pt", "PT", "EUR", "Europe/Lisbon", "Valor|Total a pagar|Pagar até|N.º da reserva|A sua reserva está confirmada|A sua reserva foi alterada|Agora em|A sua reserva foi cancelada|A partir de|até|Entradas", `
teatro | Teatro; Peças | teatro; bilhetes de teatro; peças / cultura; sair | Perguntar à Rosa; Bengaleiro | peça de teatro | teatro,peça,espetáculo | teatro;peça;palco;bilhetes | O barqueiro; Sete portas; Farsa de inverno | event ticket
cabeleireiro | Cabeleireiro; Cabelo | cabeleireiro; cabelo; marcações no cabeleireiro / marcações; beleza | Foto da franja; Cor 6.1 | marcação no cabeleireiro | cabeleireir,corte,madeixas,barba | cabeleireiro;corte;cor;salão | Corte e brushing; Madeixas; Aparar a barba | appt
malha | Malha; Lãs | tricô; lã; malha / passatempos; compras | Esticar o xaile; Agulhas 4 mm | lã para tricô | lã,tricô,novelo,malha | lã;tricô;novelos;agulhas | Merino ferrugem; Lã para meias; Algodão, dez novelos | product
seguros | Seguros; Apólices | seguros; apólices; seguro da casa / papéis; dinheiro | Fotos do sótão; Comparar em março | seguro | seguro,apólice,prémio | seguro;apólice;prémio;vencimento | Casa e recheio; Viagem, um ano; Caldeira | bill`),
  T("sv", "SE", "SEK", "Europe/Stockholm", "Kostnad|Att betala|Betalas senast|Bokningsnummer|Din bokning är bekräftad|Din bokning har ändrats|Nu den|Din bokning är avbokad|Från och med|till och med|Inträde", `
teater | Teater; Föreställningar | teater; teaterbiljetter; pjäser / kultur; nöjen | Fråga Rosa; Garderob | teaterpjäs | teater,pjäs,föreställning | teater;pjäs;scen;biljetter | Färjkarlen; Sju dörrar; Vinterfars | event ticket
frisor | Frisör; Håret | frisör; frisörtider; hår / tider; skönhet | Bild på luggen; Färg 6.1 | frisörtid | frisör,klipp,hår,skägg | frisör;klippning;färg;salong | Klippning och föning; Slingor; Skäggtrim | appt
stickning | Stickning; Garn | stickning; garn; stickmönster / hobby; inköp | Blocka sjalen; Stickor 4 mm | stickgarn | garn,stick,ull,nystan | garn;stickning;ull;stickor | Merino i rost; Strumpgarn; Bomull, tio nystan | product
forsakring | Försäkringar; Avtal | försäkringar; försäkring; hemförsäkring / papper; pengar | Foton på vinden; Jämför i mars | försäkring | försäkring,premie | försäkring;premie;förfallodag;avtal | Hem och bohag; Resa, ett år; Olycksfall | bill`),
  T("pl", "PL", "PLN", "Europe/Warsaw", "Koszt|Do zapłaty|Zapłać do|Numer rezerwacji|Rezerwacja potwierdzona|Rezerwacja została zmieniona|Teraz|Rezerwacja została anulowana|Od dnia|do dnia|Wejściówki", `
teatr | Teatr; Spektakle | teatr; bilety do teatru; spektakle / kultura; wyjścia | Zapytać Różę; Szatnia | spektakl | teatr,spektakl,sztuka | teatr;spektakl;scena;bilety | Przewoźnik; Siedem drzwi; Zimowa farsa | event ticket
fryzjer | Fryzjer; Włosy | fryzjer; wizyty u fryzjera; włosy / wizyty; uroda | Zdjęcie grzywki; Kolor 6.1 | wizyta u fryzjera | fryzjer,strzyż,włos,brod | fryzjer;strzyżenie;kolor;salon | Strzyżenie i modelowanie; Pasemka; Trymowanie brody | appt
dzianie | Dzierganie; Włóczki | robienie na drutach; włóczka; wzory na druty / hobby; zakupy | Zblokować chustę; Druty 4 mm | włóczka | włóczk,wełn,druty,motk | włóczka;wełna;druty;motki | Merino rdzawe; Wełna skarpetkowa; Bawełna, dziesięć motków | product
ubezpieczenia | Ubezpieczenia; Polisy | ubezpieczenia; polisy; ubezpieczenie domu / dokumenty; pieniądze | Zdjęcia strychu; Porównać w marcu | ubezpieczenie | ubezpiecz,polis,składk | ubezpieczenie;polisa;składka;termin | Mieszkanie; Podróże, rok; OC w życiu prywatnym | bill`),
  T("da", "DK", "DKK", "Europe/Copenhagen", "Beløb|At betale|Betales senest|Bookingnummer|Din booking er bekræftet|Din booking er ændret|Nu den|Din booking er annulleret|Fra og med|til og med|Entré", `
teater | Teater; Forestillinger | teater; teaterbilletter; skuespil / kultur; i byen | Spørg Rosa; Garderobe | teaterstykke | teater,skuespil,forestilling | teater;stykke;scene;billetter | Færgemanden; Syv døre; Vinterfarce | event ticket
frisor | Frisør; Hår | frisør; frisørtider; hår / aftaler; pleje | Billede af pandehåret; Farve 6.1 | frisørtid | frisør,klip,hår,skæg | frisør;klipning;farve;salon | Klip og føntørring; Striber; Skægtrim | appt
strik | Strikning; Garn | strikning; garn; strikkeopskrifter / hobby; indkøb | Blok sjalet; Pinde 4 mm | strikkegarn | garn,strik,uld,nøgle | garn;strikning;uld;pinde | Merino i rust; Strømpegarn; Bomuld, ti nøgler | product
forsikring | Forsikringer; Policer | forsikringer; forsikring; indboforsikring / papirer; penge | Fotos af loftet; Sammenlign i marts | forsikring | forsikring,police,præmie | forsikring;police;præmie;betaling | Indbo; Rejse, et år; Ulykke | bill`),
  T("tr", "TR", "TRY", "Europe/Istanbul", "Ücret|Ödenecek tutar|En geç|Rezervasyon no|Rezervasyonunuz onaylandı|Rezervasyonunuz değiştirildi|Şimdi|Rezervasyonunuz iptal edildi|İtibaren|kadar|Giriş", `
tiyatro | Tiyatro; Oyunlar | tiyatro; tiyatro biletleri; oyunlar / kültür; gezme | Vestiyer; Gül'e sor | tiyatro oyunu | tiyatro,oyun,sahne | tiyatro;oyun;sahne;bilet | Kayıkçı; Yedi Kapı; Kış Komedisi | event ticket
kuafor | Kuaför; Saç | kuaför; kuaför randevuları; saç / randevular; bakım | Kâkül fotoğrafı; Renk 6.1 | kuaför randevusu | kuaför,saç,kesim,sakal | kuaför;saç kesimi;boya;salon | Kesim ve fön; Röfle; Sakal düzeltme | appt
orgu | Örgü; Yünler | örgü; yün; örgü modelleri / hobi; alışveriş | Şalı ger; 4 mm şiş | örgü yünü | yün,örgü,yumak,iplik | yün;örgü;yumak;şiş | Pas rengi merinos; Çorap ipi; Pamuk, on yumak | product
sigorta | Sigortalar; Poliçeler | sigorta; sigortalar; konut sigortası / evraklar; para | Çatı katı fotoğrafları; Martta karşılaştır | sigorta | sigorta,poliçe,prim | sigorta;poliçe;prim;ödeme | Konut; Seyahat, bir yıl; Kombi | bill`),
  T("cs", "CZ", "CZK", "Europe/Prague", "Částka|K úhradě|Uhraďte do|Číslo rezervace|Rezervace je potvrzena|Rezervace byla změněna|Nyní|Rezervace byla zrušena|Ode dne|do dne|Vstupné", `
divadlo | Divadlo; Představení | divadlo; lístky do divadla; hry / kultura; zábava | Zeptat se Růženy; Šatna | divadelní hra | divadl,divadel,hra,představení | divadlo;hra;jeviště;vstupenky | Převozník; Sedmero dveří; Zimní fraška | event ticket
kadernik | Kadeřník; Vlasy | kadeřník; objednání ke kadeřníkovi; vlasy / termíny; péče | Fotka ofiny; Barva 6.1 | návštěva kadeřníka | kadeřn,střih,vlas,vous | kadeřník;střih;barva;salon | Střih a foukaná; Melír; Úprava vousů | appt
pleteni | Pletení; Vlna | pletení; vlna; návody na pletení / koníčky; nákupy | Vypnout šátek; Jehlice 4 mm | pletací příze | příze,plete,vlna,klub | příze;pletení;vlna;jehlice | Merino, rezavá; Ponožková příze; Bavlna, deset klubek | product
pojisteni | Pojištění; Smlouvy | pojištění; smlouvy; pojištění domácnosti / papíry; peníze | Fotky půdy; Porovnat v březnu | pojištění | pojišt,pojist,smlouv | pojištění;smlouva;pojistné;splatnost | Domácnost; Cestovní, na rok; Odpovědnost | bill`),
];

export const EVERYDAY = [
  { name: "Weekly shop", type: "grocery", items: ["Rice", "Bin liners", "Yoghurt", "Leeks"] }, { name: "Jobs", type: "todo", items: ["Renew library card", "Return the ladder", "Bleed radiators"] },
  { name: "Wi-Fi codes", items: ["Cottage", "Mum's"] }, { name: "Baby names", items: ["Philippa", "Rafe"] }, { name: "Street party", items: ["Trestles from no. 12", "Bunting"] },
  { name: "Under the stairs", items: ["Hoover bags", "Fuse box key"] }, { name: "Good words", items: ["Gloaming", "Susurrus"] }, { name: "Thank-you notes", items: ["Great-aunt Biddy", "The Okafors"] },
  { name: "Things on loan", items: ["Tent pegs to Lev", "Pasta maker"] }, { name: "Odd facts", items: ["Wombats, cubes"] }, { name: "Bin days", items: ["Green, alternate Fridays"] }, { name: "Light bulbs", items: ["Hall: small bayonet"] },
];
export const OPAQUE = ["Bits", "R&M", "🐌", "Etc.", "Friday", "qq", "Drawer 3", "Operation Marrow", "Heap", "Pangolin", "🍋🍋", "Crate 4", "For Lev", "Er…", "One day", "Jumble", "K.", "Green one", "⭐️", "Part 2b", "Plan C", "Biscuit tin", "Oddments", "Turnip"];
