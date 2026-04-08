// =============================================================================
// collab-notify — Supabase Edge Function
// =============================================================================
// Sends push notifications for collaboration events:
//   - New invitation received
//   - Invitation accepted
//   - Item added/checked by collaborator
//   - Collaborator started shopping
//
// Called by the iOS app after performing a collaboration action.
// In production, this would be triggered by a Postgres webhook or
// Supabase Database Webhook, but for now it's called directly.
//
// Request body:
//   { event: string, listId: string, listName?: string, recipientId: string,
//     senderName?: string, itemName?: string }
//

import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.39.3";

interface NotifyRequest {
  event: string;
  listId: string;
  listName?: string;
  recipientId: string;
  senderName?: string;
  itemName?: string;
}

serve(async (req: Request) => {
  // CORS preflight
  if (req.method === "OPTIONS") {
    return new Response("ok", {
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "POST",
        "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
      },
    });
  }

  try {
    // Authenticate the caller via the JWT in the Authorization header
    const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
    const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
    const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!;

    const authHeader = req.headers.get("authorization");
    if (!authHeader) {
      return new Response(JSON.stringify({ error: "Missing authorization header" }), {
        status: 401,
        headers: { "Content-Type": "application/json" },
      });
    }

    const authClient = createClient(supabaseUrl, anonKey, {
      global: { headers: { Authorization: authHeader } },
    });
    const { data: { user }, error: authError } = await authClient.auth.getUser();
    if (authError || !user) {
      return new Response(JSON.stringify({ error: "Unauthorized" }), {
        status: 401,
        headers: { "Content-Type": "application/json" },
      });
    }

    const body: NotifyRequest = await req.json();
    const { event, listId, listName, recipientId, senderName, itemName } = body;

    if (!event || !listId || !recipientId) {
      return new Response(JSON.stringify({ error: "Missing required fields" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    // Sanitize user-supplied strings (limit length to prevent abuse)
    const safeSenderName = (senderName ?? "Someone").slice(0, 100);
    const safeListName = (listName ?? "Shared List").slice(0, 100);
    const safeItemName = (itemName ?? "an item").slice(0, 200);

    // Use service role for cross-user lookups
    const supabase = createClient(supabaseUrl, serviceKey);

    // ── Authorization: verify the caller is the list owner or an accepted collaborator ──
    const callerId = user.id;

    // Check if caller owns the list
    const { data: ownedList } = await supabase
      .from("grocery_lists")
      .select("id")
      .eq("id", listId)
      .eq("user_id", callerId)
      .maybeSingle();

    // If not the owner, check if they're an accepted collaborator
    if (!ownedList) {
      const { data: collaboration } = await supabase
        .from("shared_lists")
        .select("id")
        .eq("list_id", listId)
        .eq("collaborator_id", callerId)
        .not("accepted_at", "is", null)
        .maybeSingle();

      if (!collaboration) {
        return new Response(JSON.stringify({ error: "Forbidden: you are not a collaborator on this list" }), {
          status: 403,
          headers: { "Content-Type": "application/json" },
        });
      }
    }

    // Verify the recipient is also a participant on this list (owner or collaborator)
    const { data: recipientOnList } = await supabase
      .from("grocery_lists")
      .select("id")
      .eq("id", listId)
      .eq("user_id", recipientId)
      .maybeSingle();

    if (!recipientOnList) {
      const { data: recipientCollab } = await supabase
        .from("shared_lists")
        .select("id")
        .eq("list_id", listId)
        .eq("collaborator_id", recipientId)
        .not("accepted_at", "is", null)
        .maybeSingle();

      if (!recipientCollab) {
        return new Response(JSON.stringify({ error: "Forbidden: recipient is not a collaborator on this list" }), {
          status: 403,
          headers: { "Content-Type": "application/json" },
        });
      }
    }

    // ── Check recipient's notification preferences ──
    const { data: profile } = await supabase
      .from("clearlist_profiles")
      .select("notify_collab_invites, notify_collab_activity, notify_collab_presence")
      .eq("id", recipientId)
      .single();

    if (!profile) {
      return new Response(JSON.stringify({ skipped: true, reason: "No profile found" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }

    const isEnabled = shouldNotify(event, profile);
    if (!isEnabled) {
      return new Response(JSON.stringify({ skipped: true, reason: "Notifications disabled" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }

    // Build notification content from sanitized inputs
    const notification = buildNotification(event, {
      listName: safeListName,
      senderName: safeSenderName,
      itemName: safeItemName,
    });

    // Store notification for in-app delivery — attribute to the CALLER, not the recipient
    await supabase.from("shared_list_activity").insert({
      list_id: listId,
      user_id: callerId,
      action: `notification_${event}`,
      item_name: notification.body,
      metadata: {
        title: notification.title,
        body: notification.body,
        event,
        senderName: safeSenderName,
        recipientId,
      },
    });

    return new Response(JSON.stringify({ sent: true, notification }), {
      status: 200,
      headers: { "Content-Type": "application/json" },
    });
  } catch (err) {
    return new Response(JSON.stringify({ error: (err as Error).message }), {
      status: 500,
      headers: { "Content-Type": "application/json" },
    });
  }
});

function shouldNotify(
  event: string,
  profile: { notify_collab_invites: boolean; notify_collab_activity: boolean; notify_collab_presence: boolean }
): boolean {
  switch (event) {
    case "invitation_received":
    case "invitation_accepted":
      return profile.notify_collab_invites !== false;
    case "item_added":
    case "item_checked":
    case "item_removed":
      return profile.notify_collab_activity !== false;
    case "started_shopping":
      return profile.notify_collab_presence !== false;
    default:
      return true;
  }
}

function buildNotification(
  event: string,
  ctx: { listName: string; senderName: string; itemName: string }
): { title: string; body: string } {
  switch (event) {
    case "invitation_received":
      return {
        title: "New List Invitation",
        body: `${ctx.senderName} invited you to collaborate on "${ctx.listName}"`,
      };
    case "invitation_accepted":
      return {
        title: "Invitation Accepted",
        body: `${ctx.senderName} accepted your invitation to "${ctx.listName}"`,
      };
    case "item_added":
      return {
        title: ctx.listName,
        body: `${ctx.senderName} added ${ctx.itemName}`,
      };
    case "item_checked":
      return {
        title: ctx.listName,
        body: `${ctx.senderName} checked off ${ctx.itemName}`,
      };
    case "item_removed":
      return {
        title: ctx.listName,
        body: `${ctx.senderName} removed ${ctx.itemName}`,
      };
    case "started_shopping":
      return {
        title: ctx.listName,
        body: `${ctx.senderName} started shopping`,
      };
    default:
      return {
        title: ctx.listName,
        body: `${ctx.senderName} updated the list`,
      };
  }
}
