// Shared-list bills (20261107160000) on the recovered live schema and every
// pending migration, with the trip fixture's people and trip. Not a test file
// itself.
import { editor, id, other, owner, pending, R, S1, stranger, T1, tripFixture, viewer, XR, XS } from "./trips-fixture.mjs";

export { editor, id, other, owner, pending, R, S1, stranger, T1, viewer, XR, XS };
export const BILLS = "20261107160000";
/** One unit of a line, in parts (lcm 1..16). */
export const U = 720720;
// Two more editors of the dinner list: Paula pays bill B, Evan is just an editor.
export const payer = id(7), editor2 = id(8);
// Olive's dinner list L, Xavi's own list XL.
export const L = id(50), XL = id(51);
// Bill B on L (by Eddie, paid by Paula): places for Olive, Eddie, Paula, Evan, Vera, Pat and the guest Gus;
// Peroni (3 x 5.50) and Pasta (12.00).
export const B = id(60), pO = id(61), pE = id(62), pP = id(63), pEv = id(64), pV = id(65), pPat = id(66), pG = id(67);
export const peroni = id(68), pasta = id(69);
// Bill B2 on L (by Eddie): one line and nobody on it yet, for joining.
export const B2 = id(90), l2 = id(92);
// Bill BC on L, closed (by Eddie, paid by Paula).
export const BC = id(93), pEC = id(94), pPC = id(95), pVC = id(96), lC = id(97);
// Xavi's bill XB on XL, and a bill SB on the sub-stop T1 of Olive's trip R, and XSB on Xavi's stop XS.
export const XB = id(70), pX = id(71), lX = id(72);
export const SB = id(80), pSO = id(81), lS = id(82);
export const XSB = id(85), pXS = id(86), lXS = id(87);

/**
 * The trip fixture (Olive owns trip R shared with Eddie, Vera and Pat; Xavi's
 * trip XR; Sam on nothing), plus Paula and Evan, Olive's dinner list L shared
 * with all of them, and the bills above, written as the service role would
 * (the triggers run, with no caller).
 */
export async function billFixture({ skip = [] } = {}) {
  const f = await tripFixture({ skip });
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${payer}','paula@example.test'),('${editor2}','evan@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${payer}','Paula','paula@example.test'),('${editor2}','Evan','evan@example.test');
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${R}','${payer}','editor','Paula');
    INSERT INTO grocery_lists(id,user_id,name,emoji,list_type) VALUES ('${L}','${owner}','Dinner club','🍝','general'),
      ('${XL}','${other}','Xavi''s','🥘','general');
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${L}','${owner}','owner','Olive'),('${L}','${editor}','editor','Eddie'),
      ('${L}','${payer}','editor','Paula'),('${L}','${editor2}','editor','Evan'),('${L}','${viewer}','viewer','Vera'),
      ('${L}','${pending}','editor','Pat'),('${XL}','${other}','owner','Xavi');
    INSERT INTO bills(id,list_id,created_by,source,currency,merchant) VALUES
      ('${B}','${L}','${editor}','scan','GBP','Dishoom'),('${B2}','${L}','${editor}','manual','GBP',NULL),
      ('${BC}','${L}','${editor}','manual','GBP','Closed one'),
      ('${XB}','${XL}','${other}','manual','EUR','Casa'),('${SB}','${T1}','${owner}','scan','EUR','Da Enzo'),
      ('${XSB}','${XS}','${other}','manual','EUR','Botín');
    INSERT INTO bill_participants(id,bill_id,user_id,name,position) VALUES
      ('${pO}','${B}','${owner}',NULL,0),('${pE}','${B}','${editor}',NULL,1),('${pP}','${B}','${payer}',NULL,2),
      ('${pEv}','${B}','${editor2}',NULL,3),('${pV}','${B}','${viewer}',NULL,4),('${pPat}','${B}','${pending}',NULL,5),
      ('${pG}','${B}',NULL,'Gus',6),
      ('${pEC}','${BC}','${editor}',NULL,0),('${pPC}','${BC}','${payer}',NULL,1),('${pVC}','${BC}','${viewer}',NULL,2),
      ('${pX}','${XB}','${other}',NULL,0),('${pSO}','${SB}','${owner}',NULL,0),('${pXS}','${XSB}','${other}',NULL,0);
    INSERT INTO bill_lines(id,bill_id,name,quantity,unit_price_minor,total_minor,position) VALUES
      ('${peroni}','${B}','Peroni',3,550,1650,0),('${pasta}','${B}','Pasta',1,NULL,1200,1),('${l2}','${B2}','Chips',1,NULL,400,0),
      ('${lC}','${BC}','Cake',1,NULL,600,0),('${lX}','${XB}','Paella',2,NULL,3000,0),('${lS}','${SB}','Supplì',4,NULL,1600,0),
      ('${lXS}','${XSB}','Cochinillo',1,NULL,2600,0);
    UPDATE bills SET payer_participant_id='${pP}' WHERE id='${B}';
    UPDATE bills SET payer_participant_id='${pPC}' WHERE id='${BC}';
    UPDATE bills SET status='closed' WHERE id='${BC}';`);

  /** An absolute claim, as the apps send it: an upsert on (line_id, participant_id). */
  const claim = (uid, line, participant, parts) => f.as(uid,
    `INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$3)
     ON CONFLICT (line_id,participant_id) DO UPDATE SET line_id=EXCLUDED.line_id, participant_id=EXCLUDED.participant_id, parts=EXCLUDED.parts`,
    [line, participant, parts]);
  /** The stored parts of one claim (undefined: no row). */
  const parts = async (line, participant) => (await f.db.query("SELECT parts FROM bill_claims WHERE line_id=$1 AND participant_id=$2",
    [line, participant])).rows[0]?.parts;
  /** Every claim on [line] as {participant: parts}. */
  const claims = async line => Object.fromEntries((await f.db.query("SELECT participant_id, parts FROM bill_claims WHERE line_id=$1 ORDER BY participant_id",
    [line])).rows.map(r => [r.participant_id, r.parts]));
  return { ...f, claim, parts, claims };
}
