// supabase/functions/parse-natural-language/index.ts
//
// Edge Function: Natural Language → Structured Shopping List
// Uses Claude to parse free-form text into categorized, quantified items.
//
// Request:  POST { "text": "stuff for tacos for 4 people" }
// Response: { "items": [...], "list_name": "Taco Night" }

import { serve } from "https://deno.land/std@0.208.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.39.3";

const ANTHROPIC_API_KEY = Deno.env.get("ANTHROPIC_API_KEY");
const MODEL = "claude-sonnet-4-6";

const SYSTEM_PROMPT = `You are a grocery and shopping list assistant. The user will describe what they need in natural language. Parse their input into structured shopping list items.

Return ONLY valid JSON with this exact structure:
{
  "list_name": "optional suggested list name or null",
  "items": [
    {
      "name": "item name",
      "quantity": 1,
      "unit": "each",
      "category": "produce",
      "emoji": "🥑"
    }
  ]
}

Categories must be one of: produce, meatSeafood, dairy, bakery, cannedPantry, frozen, beverages, snacks, spicesCondiments, household, cleaning, healthPharmacy, other

Rules:
- Infer quantities from context (e.g., "for 4 people" means scale up)
- Use appropriate units (kg, g, L, ml, pack, bunch, dozen, each)
- Assign correct emoji for each item
- Assign the correct grocery category
- If the input mentions a recipe or meal, break it into individual ingredients
- Keep item names concise (e.g., "chicken breast" not "boneless skinless chicken breast fillets")`;

serve(async (req: Request) => {
  // CORS
  if (req.method === "OPTIONS") {
    return new Response("ok", {
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "POST, OPTIONS",
        "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
      },
    });
  }

  try {
    // Authenticate the caller via the JWT in the Authorization header
    const authHeader = req.headers.get("authorization");
    if (!authHeader) {
      return new Response(JSON.stringify({ error: "Missing authorization header" }), {
        status: 401,
        headers: { "Content-Type": "application/json" },
      });
    }

    const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
    const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!;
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

    if (!ANTHROPIC_API_KEY) {
      return new Response(JSON.stringify({ error: "ANTHROPIC_API_KEY not configured" }), {
        status: 500,
        headers: { "Content-Type": "application/json" },
      });
    }

    const { text } = await req.json();
    if (!text || typeof text !== "string" || text.trim().length === 0) {
      return new Response(JSON.stringify({ error: "Missing or empty 'text' field" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    }

    // Call Claude API
    const response = await fetch("https://api.anthropic.com/v1/messages", {
      method: "POST",
      headers: {
        "x-api-key": ANTHROPIC_API_KEY,
        "anthropic-version": "2023-06-01",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        model: MODEL,
        max_tokens: 2048,
        system: SYSTEM_PROMPT,
        messages: [{ role: "user", content: text.trim() }],
      }),
    });

    if (!response.ok) {
      const errorBody = await response.text();
      console.error("Claude API error:", response.status, errorBody);
      return new Response(JSON.stringify({ error: "AI parsing temporarily unavailable" }), {
        status: 502,
        headers: { "Content-Type": "application/json" },
      });
    }

    const claudeResponse = await response.json();
    const content = claudeResponse.content?.[0]?.text;

    if (!content) {
      return new Response(JSON.stringify({ error: "Empty response from Claude" }), {
        status: 502,
        headers: { "Content-Type": "application/json" },
      });
    }

    // Extract JSON from Claude's response (may be wrapped in markdown code fences)
    let jsonStr = content;
    const jsonMatch = content.match(/```(?:json)?\s*([\s\S]*?)```/);
    if (jsonMatch) {
      jsonStr = jsonMatch[1].trim();
    } else {
      const braceMatch = content.match(/\{[\s\S]*\}/);
      if (braceMatch) {
        jsonStr = braceMatch[0];
      }
    }

    const parsed = JSON.parse(jsonStr);

    return new Response(JSON.stringify(parsed), {
      headers: {
        "Content-Type": "application/json",
        "Access-Control-Allow-Origin": "*",
      },
    });
  } catch (error) {
    return new Response(JSON.stringify({ error: "Failed to parse input" }), {
      status: 500,
      headers: { "Content-Type": "application/json" },
    });
  }
});
