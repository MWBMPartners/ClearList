import {serviceAdapter} from '../_shared/supabase.ts';
import {cacheKeyer,configured,supabaseAppleStore} from '../_shared/apple.ts';
import {createPlacesHandler} from '../places/handler.ts';
import {createTripAIHandler} from './handler.ts';
const env=(key:string)=>Deno.env.get(key)??'';
const places=createPlacesHandler(supabaseAppleStore(serviceAdapter),fetch,configured({teamID:env('APPLE_TEAM_ID'),keyID:env('MAPS_KEY_ID'),privateKey:env('MAPS_PRIVATE_KEY')}),{cacheKey:cacheKeyer(env('CACHE_KEY_SECRET'),env('SUPABASE_SERVICE_ROLE_KEY'))});
Deno.serve(createTripAIHandler(serviceAdapter,{enabled:env('TRIP_AI_ENABLED')==='true',key:env('ANTHROPIC_API_KEY')},places));
