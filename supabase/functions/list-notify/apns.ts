/** Apple Push Notification service: moved to _shared/push.ts (the Smart Inbox notifier sends through it too). */

export {
  APNS_HOSTS, isDeadToken, providerToken, resetProviderToken, sendPush,
  type ApnsConfig, type ApnsEnvironment, type Device, type PushResult,
} from "../_shared/push.ts";
