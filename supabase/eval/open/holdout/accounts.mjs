import { account } from "../format.mjs";

export default [
  account("h-sunniva", [
    "A1|hmm, yes|Glassblowing afternoon;Night kayaking|Things that sound fun", "A2|Bits for the narrowboat|Fender rope;Bilge pump|Upkeep of the boat",
    "A3|Ferment corner|Kimchi jar;Rye starter", "A4|The Filing Goblin|Mooring licence letter", "A5|Us lot|Rota for the stove||shared",
  ], ["craft workshop>A1", "boat part>A2"]),
  account("h-tobiah", [
    "A1|Bits for the narrowboat|Old postcards of barges;Canal history talk|Outings about canals", "A2|Sheds & such|Fender rope;Stove glass|Parts to buy",
    "A3|Never again|Escape room", "A4|Yes please|Jazz brunch;Ceilidh",
  ], ["craft workshop>A4", "boat part>A2"]),
  account("h-wren", [
    "A1|🐝|Frames;Smoker fuel|Beekeeping", "A2|Band stuff|Spare reeds;Music stand|Clarinet and wind band", "A3|For Pim|Dinosaur torch;Wellies size 9|Present ideas for Pim",
    "A4|Someday maybe|Northern lights trip", "A5|Parents' evening & co|PE kit||shared",
  ], ["gift idea>A3"]),
  account("h-ozan", [
    "A1|Bench|Chisel set;Glue pot|Woodworking", "A2|Bench press days|Chalk;Lifting straps|Gym", "A3|Kiln log|Celadon glaze;Cone 6 test|Pottery", "A4|Loose ends|Post the parcel",
  ], []),
  account("h-priya", [
    "A1|Monsoon|Umbrella repair", "A2|Green folder|Tenancy deposit;Council letter|Papers about the flat", "A3|Sundays|Dosa batter;Temple visit", "A4|Sundays (spare)|Laundry",
    "A5|Flatmates|Loo roll||shared",
  ], ["paperwork>A2"]),
  account("h-mateus", [
    "A1|Coisas|Pneu da bicicleta", "A2|Para a mota|Óleo;Capacete|Motorbike", "A3|Concertos?|Fado na adega", "A4|Aquário|Teste de nitratos;Comida para peixes",
  ], []),
  account("h-ingrid", [
    "A1|Hytta|Ved;Takpapp|The cabin", "A2|Strikking|Garn til genser|Knitting", "A3|Kanskje|Fuglekasse", "A4|Ymse|",
  ], ["knitting>A2"]),
];
