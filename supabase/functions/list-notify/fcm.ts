/** Firebase Cloud Messaging: moved to _shared/fcm.ts (the Smart Inbox notifier sends through it too). */

export {
  FCM_CHANNEL, fcmAccessToken, INBOX_FCM_CHANNEL, isDeadFcmToken, resetFcmAccessToken, sendFcm, sendFcmMessage,
  type FcmConfig,
} from "../_shared/fcm.ts";
