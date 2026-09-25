import { supabaseUrl } from "./config";
import { guessItem, parseQuantity } from "./emoji";
import { randomToken, stamp } from "./links";
import { supabase } from "./supabase";
import type {
  AcceptInviteResult,
  ActivityRow,
  GroceryList,
  InvitePreview,
  ListItem,
  ListMember,
  ShareInvite,
} from "./types";

function fail(error: { message: string } | null, fallback: string): never {
  throw new Error(error?.message || fallback);
}

function num(value: unknown, fallback = 0): number {
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (typeof value === "string" && value.trim() !== "") {
    const n = Number(value);
    if (Number.isFinite(n)) return n;
  }
  return fallback;
}

function asItem(row: ListItem): ListItem {
  return {
    ...row,
    quantity: num(row.quantity, 1),
    price: row.price == null ? null : num(row.price),
    sort_order: num(row.sort_order),
  };
}

function asList(row: GroceryList): GroceryList {
  return { ...row, budget: row.budget == null ? null : num(row.budget) };
}

export async function fetchVisibleLists(): Promise<GroceryList[]> {
  const { data, error } = await supabase
    .from("grocery_lists")
    .select("*")
    .is("deleted_at", null)
    .order("updated_at", { ascending: false });
  if (error) fail(error, "Couldn't load your lists.");
  return ((data ?? []) as GroceryList[]).map(asList);
}

export async function fetchMyMemberships(): Promise<ListMember[]> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) return [];
  const { data, error } = await supabase
    .from("list_shares")
    .select("*")
    .eq("user_id", uid);
  if (error) fail(error, "Couldn't load sharing.");
  return (data ?? []) as ListMember[];
}

export async function createList(input: {
  name: string;
  emoji: string;
  listType: string;
  accent: string;
  displayName: string | null;
}): Promise<string> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) throw new Error("Sign in to create a list.");
  const id = crypto.randomUUID();
  const now = stamp();
  const { error } = await supabase.from("grocery_lists").insert({
    id,
    user_id: uid,
    name: input.name.trim(),
    emoji: input.emoji,
    list_type: input.listType,
    accent_color_hex: input.accent,
    updated_at: now,
  });
  if (error) fail(error, "Couldn't create the list.");

  const membership: Record<string, string> = {
    list_id: id,
    user_id: uid,
    role: "owner",
  };
  if (input.displayName) membership.display_name = input.displayName;
  const { error: shareError } = await supabase.from("list_shares").insert(membership);
  if (shareError) fail(shareError, "The list was created, but sharing couldn't be turned on.");
  return id;
}

export async function fetchItems(listId: string): Promise<ListItem[]> {
  const { data, error } = await supabase
    .from("list_items")
    .select("*")
    .eq("list_id", listId)
    .is("deleted_at", null)
    .order("sort_order", { ascending: true });
  if (error) fail(error, "Couldn't load items.");
  return ((data ?? []) as ListItem[]).map(asItem);
}

export async function addItem(listId: string, rawName: string, displayName: string): Promise<void> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) throw new Error("Sign in to add items.");
  const parsed = parseQuantity(rawName);
  if (!parsed.name) throw new Error("Type an item name.");
  const guess = guessItem(parsed.name);
  const { error } = await supabase.from("list_items").insert({
    id: crypto.randomUUID(),
    list_id: listId,
    user_id: uid,
    name: parsed.name,
    emoji: guess.emoji,
    quantity: parsed.quantity,
    unit: "each",
    category: guess.category,
    is_checked: false,
    source: "manual",
    sort_order: Date.now() % 1_000_000_000,
    updated_at: stamp(),
    deleted_at: null,
  });
  if (error) fail(error, "Couldn't add that item.");
  await logActivity(listId, "added", parsed.name, guess.emoji, displayName);
}

export async function setChecked(
  item: ListItem,
  checked: boolean,
  displayName: string,
): Promise<void> {
  const { error } = await supabase
    .from("list_items")
    .update({
      is_checked: checked,
      checked_at: checked ? stamp() : null,
      checked_by: checked ? displayName : null,
      updated_at: stamp(),
    })
    .eq("id", item.id);
  if (error) fail(error, "Couldn't update that item.");
  await logActivity(
    item.list_id,
    checked ? "checked" : "unchecked",
    item.name,
    item.emoji,
    displayName,
  );
}

export async function softDeleteItem(item: ListItem, displayName: string): Promise<void> {
  const { error } = await supabase
    .from("list_items")
    .update({ deleted_at: stamp(), updated_at: stamp() })
    .eq("id", item.id);
  if (error) fail(error, "Couldn't remove that item.");
  await logActivity(item.list_id, "deleted", item.name, item.emoji, displayName);
}

export async function fetchMembers(listId: string): Promise<ListMember[]> {
  const { data, error } = await supabase
    .from("list_shares")
    .select("*")
    .eq("list_id", listId)
    .order("joined_at", { ascending: true });
  if (error) fail(error, "Couldn't load members.");
  return (data ?? []) as ListMember[];
}

export async function fetchActivity(listId: string): Promise<ActivityRow[]> {
  const { data, error } = await supabase
    .from("list_activity")
    .select("*")
    .eq("list_id", listId)
    .order("created_at", { ascending: false })
    .limit(30);
  if (error) return [];
  return (data ?? []) as ActivityRow[];
}

async function logActivity(
  listId: string,
  action: string,
  itemName: string | null,
  itemEmoji: string | null,
  displayName: string,
): Promise<void> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) return;
  await supabase.from("list_activity").insert({
    list_id: listId,
    user_id: uid,
    user_name: displayName || "Someone",
    action,
    item_name: itemName,
    item_emoji: itemEmoji,
  });
}

export async function fetchInvites(listId: string): Promise<ShareInvite[]> {
  const now = stamp();
  const { data, error } = await supabase
    .from("share_invites")
    .select("id,list_id,token,role,expires_at,used_by")
    .eq("list_id", listId)
    .is("used_by", null)
    .gt("expires_at", now)
    .order("created_at", { ascending: false });
  if (error) fail(error, "Couldn't load invite links.");
  return (data ?? []) as ShareInvite[];
}

export async function createInvite(listId: string, role: "editor" | "viewer"): Promise<ShareInvite> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) throw new Error("Sign in to invite people.");
  const expires = new Date(Date.now() + 7 * 24 * 3600 * 1000);
  const { data, error } = await supabase
    .from("share_invites")
    .insert({
      list_id: listId,
      invited_by: uid,
      role,
      token: randomToken(),
      expires_at: stamp(expires),
    })
    .select("id,list_id,token,role,expires_at,used_by")
    .single();
  if (error) fail(error, "Couldn't create an invite.");
  return data as ShareInvite;
}

export async function revokeInvite(id: string): Promise<void> {
  const { error } = await supabase.from("share_invites").delete().eq("id", id);
  if (error) fail(error, "Couldn't revoke that link.");
}

export async function updateMemberRole(listId: string, userId: string, role: string): Promise<void> {
  const { error } = await supabase
    .from("list_shares")
    .update({ role })
    .eq("list_id", listId)
    .eq("user_id", userId);
  if (error) fail(error, "Couldn't change that role.");
}

export async function removeMember(listId: string, userId: string): Promise<void> {
  const { error } = await supabase
    .from("list_shares")
    .delete()
    .eq("list_id", listId)
    .eq("user_id", userId);
  if (error) fail(error, "Couldn't remove that member.");
}

export async function leaveList(listId: string, displayName: string): Promise<void> {
  const { data: userData } = await supabase.auth.getUser();
  const uid = userData.user?.id;
  if (!uid) throw new Error("Sign in first.");
  await logActivity(listId, "left", null, null, displayName);
  const { error } = await supabase
    .from("list_shares")
    .delete()
    .eq("list_id", listId)
    .eq("user_id", uid);
  if (error) fail(error, "Couldn't leave the list.");
}

export async function stopSharing(listId: string): Promise<void> {
  const invites = await supabase.from("share_invites").delete().eq("list_id", listId);
  if (invites.error) fail(invites.error, "Couldn't stop sharing.");
  const shares = await supabase.from("list_shares").delete().eq("list_id", listId);
  if (shares.error) fail(shares.error, "Couldn't stop sharing.");
}

export async function setDisplayName(name: string): Promise<void> {
  const { error } = await supabase.rpc("set_display_name", { p_name: name });
  if (error) fail(error, "Couldn't save your name.");
}

export async function previewInvite(token: string): Promise<InvitePreview> {
  const rpc = await supabase.rpc("preview_invite", { p_token: token });
  if (!rpc.error && rpc.data && typeof rpc.data === "object") {
    return rpc.data as InvitePreview;
  }

  // Signed-out browsers can't call the RPC until migration 014 is applied.
  // The join Edge Function (service role) can preview the same token.
  try {
    const url = new URL("/functions/v1/join", supabaseUrl);
    url.searchParams.set("token", token);
    url.searchParams.set("format", "json");
    const res = await fetch(url, { headers: { Accept: "application/json" } });
    const contentType = res.headers.get("content-type") ?? "";
    if (res.ok && contentType.includes("application/json")) {
      return (await res.json()) as InvitePreview;
    }
  } catch {
    // CORS or network — fall through to the RPC error.
  }

  if (rpc.error) {
    const denied = /permission denied/i.test(rpc.error.message);
    if (denied) {
      return {
        error: "Sign in to see this invite. The link itself is the invitation.",
      };
    }
    return { error: rpc.error.message };
  }
  return { error: "This invite link is invalid or has expired." };
}

export async function acceptInvite(token: string): Promise<AcceptInviteResult> {
  const { data, error } = await supabase.rpc("accept_invite", { p_token: token });
  if (error) fail(error, "Couldn't join this list.");
  return (data ?? {}) as AcceptInviteResult;
}

export function activitySentence(row: ActivityRow): string {
  const who = row.user_name || "Someone";
  const item = row.item_name ? `${row.item_emoji ? row.item_emoji + " " : ""}${row.item_name}` : "";
  switch (row.action) {
    case "added":
      return `${who} added ${item}`;
    case "checked":
      return `${who} checked off ${item}`;
    case "unchecked":
      return `${who} unchecked ${item}`;
    case "deleted":
      return `${who} removed ${item}`;
    case "joined":
      return `${who} joined the list`;
    case "left":
      return `${who} left the list`;
    default:
      return `${who} ${row.action}${item ? " " + item : ""}`;
  }
}

export function money(amount: number, currency = "GBP"): string {
  return new Intl.NumberFormat(undefined, { style: "currency", currency }).format(amount);
}
