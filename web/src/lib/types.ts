export interface GroceryList {
  id: string;
  user_id: string;
  name: string;
  emoji: string;
  list_type: string;
  accent_color_hex: string;
  is_pinned: boolean;
  is_archived: boolean;
  is_permanent: boolean;
  budget: number | null;
  updated_at: string;
  deleted_at: string | null;
}

export interface ListItem {
  id: string;
  list_id: string;
  user_id: string;
  name: string;
  emoji: string | null;
  quantity: number;
  unit: string;
  category: string;
  sort_order: number;
  is_checked: boolean;
  checked_at: string | null;
  checked_by: string | null;
  notes: string | null;
  price: number | null;
  source: string;
  deleted_at: string | null;
  updated_at: string;
}

export interface ListMember {
  id: string;
  list_id: string;
  user_id: string;
  role: "owner" | "editor" | "viewer" | string;
  display_name: string | null;
  joined_at: string | null;
}

export interface ShareInvite {
  id: string;
  list_id: string;
  token: string;
  role: string;
  expires_at: string;
  used_by: string | null;
}

export interface ActivityRow {
  id: string;
  list_id: string;
  user_id: string;
  user_name: string;
  action: string;
  item_name: string | null;
  item_emoji: string | null;
  created_at: string;
}

export interface InvitePreview {
  error?: string;
  list_name?: string;
  list_emoji?: string;
  role?: string;
  inviter_name?: string;
  item_count?: number;
}

export interface AcceptInviteResult {
  success?: boolean;
  error?: string;
  already_member?: boolean;
  role?: string;
  list_id?: string;
  list_name?: string;
  list_emoji?: string;
}
