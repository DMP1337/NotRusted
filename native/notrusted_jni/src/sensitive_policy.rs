use core::ffi::{c_char, c_void};
use sha2::{Digest, Sha256};

const TRANSFER_STAR_GIFT: u32 = 0x7f18176a;
const UPDATE_STAR_GIFT_PRICE: u32 = 0xedbe6ccb;
const CONVERT_STAR_GIFT: u32 = 0x74bf076b;
const UPGRADE_STAR_GIFT: u32 = 0xaed6e4f5;
const GET_STAR_GIFT_WITHDRAWAL_URL: u32 = 0xc8ca817b;
const WITHDRAW_STAR_GIFT: u32 = 0xec2030ae;
const DELETE_STAR_GIFT: u32 = 0x3cdaf8aa;
const CRAFT_STAR_GIFT: u32 = 0xb0f9684f;
const SEND_STARS_FORM: u32 = 0x7998c914;
const SEND_PAYMENT_FORM: u32 = 0x2d03522f;
const SEND_PAID_REACTION: u32 = 0x58bbcb50;
const FULFILL_STARS_SUBSCRIPTION: u32 = 0xcc5bebb3;
const CHANGE_STARS_SUBSCRIPTION: u32 = 0xc7770878;
const SEND_STAR_GIFT_OFFER: u32 = 0x8fb86b41;
const GET_STARS_REVENUE_WITHDRAWAL_URL: u32 = 0x2433dc92;
const ACCEPT_LOGIN_TOKEN: u32 = 0xe894ad4d;
const EXPORT_AUTHORIZATION: u32 = 0xe5bfffcd;
const RESET_AUTHORIZATIONS: u32 = 0x9fab0d1a;
const RESET_AUTHORIZATION: u32 = 0xdf77f3bc;
const RESET_WEB_AUTHORIZATION: u32 = 0x2d01b9ef;
const RESET_WEB_AUTHORIZATIONS: u32 = 0x682d2594;
const DELETE_ACCOUNT: u32 = 0x418d4e0b;
const UPDATE_PASSWORD_SETTINGS: u32 = 0xa59b102f;
const RESET_PASSWORD: u32 = 0x9308ce1b;
const CHANGE_PHONE: u32 = 0x70c32edb;
const UPDATE_CONNECTED_BOT: u32 = 0x66a08c7e;
const ACCEPT_AUTHORIZATION: u32 = 0xf3ed4c73;
const EDIT_CREATOR: u32 = 0x8f38cd1f;
const EDIT_ADMIN: u32 = 0x9a98ad68;
const DELETE_CHANNEL: u32 = 0xc0111fe3;
const UPDATE_CHANNEL_USERNAME: u32 = 0x3514b3de;
const TOGGLE_CHANNEL_USERNAME: u32 = 0x50f24105;
const UPDATE_USERNAME: u32 = 0x3e0bdd7c;
const TOGGLE_USERNAME: u32 = 0x58d6b376;
const SET_AUTHORIZATION_TTL: u32 = 0xbf899aa0;
const SEND_TRANSFER: u32 = 0xd9e5d9e2;
const EXPORT_SECRET_PHRASE: u32 = 0x9077c9ac;
const REPLACE_WALLET: u32 = 0xd8c72eec;
const ENABLE_BACKUP: u32 = 0x4500c525;
const DISABLE_BACKUP: u32 = 0x0b0bf0da;
const TON_CONNECT_SUBMIT_CONNECT_RESULT: u32 = 0xc2c00779;
const TON_CONNECT_SUBMIT_RESPONSE: u32 = 0xfac67d3c;

const SEND_MESSAGE: u32 = 0xfef48f62;
const SEND_MEDIA: u32 = 0x57af76ca;
const FORWARD_MESSAGES: u32 = 0x13704a7c;
const SEND_MULTI_MEDIA: u32 = 0x1bf89d74;
const SEND_INLINE_BOT_RESULT: u32 = 0xc0cf7646;
const SEARCH_POSTS: u32 = 0xf2c4f24d;
const SEND_GROUP_CALL_MESSAGE: u32 = 0xb1d11410;
const ASSIGN_USERNAME: u32 = 0x62c97de4;

const CONFIRM_REQUIRED: &[(u32, &[u8])] = &[
    (TRANSFER_STAR_GIFT, b"payments.transferStarGift\0"),
    (UPDATE_STAR_GIFT_PRICE, b"payments.updateStarGiftPrice\0"),
    (CONVERT_STAR_GIFT, b"payments.convertStarGift\0"),
    (UPGRADE_STAR_GIFT, b"payments.upgradeStarGift\0"),
    (GET_STAR_GIFT_WITHDRAWAL_URL, b"payments.getStarGiftWithdrawalUrl\0"),
    (WITHDRAW_STAR_GIFT, b"payments.withdrawStarGift\0"),
    (DELETE_STAR_GIFT, b"payments.deleteStarGift\0"),
    (CRAFT_STAR_GIFT, b"payments.craftStarGift\0"),
    (SEND_STARS_FORM, b"payments.sendStarsForm\0"),
    (SEND_PAYMENT_FORM, b"payments.sendPaymentForm\0"),
    (SEND_PAID_REACTION, b"messages.sendPaidReaction\0"),
    (FULFILL_STARS_SUBSCRIPTION, b"payments.fulfillStarsSubscription\0"),
    (CHANGE_STARS_SUBSCRIPTION, b"payments.changeStarsSubscription\0"),
    (SEND_STAR_GIFT_OFFER, b"payments.sendStarGiftOffer\0"),
    (GET_STARS_REVENUE_WITHDRAWAL_URL, b"payments.getStarsRevenueWithdrawalUrl\0"),
    (ACCEPT_LOGIN_TOKEN, b"auth.acceptLoginToken\0"),
    (EXPORT_AUTHORIZATION, b"auth.exportAuthorization\0"),
    (RESET_AUTHORIZATIONS, b"auth.resetAuthorizations\0"),
    (RESET_AUTHORIZATION, b"account.resetAuthorization\0"),
    (RESET_WEB_AUTHORIZATION, b"account.resetWebAuthorization\0"),
    (RESET_WEB_AUTHORIZATIONS, b"account.resetWebAuthorizations\0"),
    (DELETE_ACCOUNT, b"account.deleteAccount\0"),
    (UPDATE_PASSWORD_SETTINGS, b"account.updatePasswordSettings\0"),
    (RESET_PASSWORD, b"account.resetPassword\0"),
    (CHANGE_PHONE, b"account.changePhone\0"),
    (UPDATE_CONNECTED_BOT, b"account.updateConnectedBot\0"),
    (ACCEPT_AUTHORIZATION, b"account.acceptAuthorization\0"),
    (EDIT_CREATOR, b"channels.editCreator\0"),
    (EDIT_ADMIN, b"channels.editAdmin\0"),
    (DELETE_CHANNEL, b"channels.deleteChannel\0"),
    (UPDATE_CHANNEL_USERNAME, b"channels.updateUsername\0"),
    (TOGGLE_CHANNEL_USERNAME, b"channels.toggleUsername\0"),
    (UPDATE_USERNAME, b"account.updateUsername\0"),
    (TOGGLE_USERNAME, b"account.toggleUsername\0"),
    (SET_AUTHORIZATION_TTL, b"account.setAuthorizationTTL\0"),
    (SEND_TRANSFER, b"wallet.sendTransfer\0"),
    (EXPORT_SECRET_PHRASE, b"wallet.exportSecretPhrase\0"),
    (REPLACE_WALLET, b"wallet.replaceWallet\0"),
    (ENABLE_BACKUP, b"wallet.enableBackup\0"),
    (DISABLE_BACKUP, b"wallet.disableBackup\0"),
    (TON_CONNECT_SUBMIT_CONNECT_RESULT, b"wallet.tonConnectSubmitConnectResult\0"),
    (TON_CONNECT_SUBMIT_RESPONSE, b"wallet.tonConnectSubmitResponse\0"),
];

const FLAGGED_REQUESTS: &[(u32, u32, &[u8])] = &[
    (SEND_MESSAGE, (1u32 << 21) | (1u32 << 19), b"messages.sendMessage\0"),
    (SEND_MEDIA, (1u32 << 21) | (1u32 << 19), b"messages.sendMedia\0"),
    (FORWARD_MESSAGES, (1u32 << 21) | (1u32 << 19), b"messages.forwardMessages\0"),
    (SEND_MULTI_MEDIA, (1u32 << 21) | (1u32 << 19), b"messages.sendMultiMedia\0"),
    (SEND_INLINE_BOT_RESULT, 1u32 << 21, b"messages.sendInlineBotResult\0"),
    (SEARCH_POSTS, 1u32 << 2, b"channels.searchPosts\0"),
    (SEND_GROUP_CALL_MESSAGE, 1u32 << 0, b"phone.sendGroupCallMessage\0"),
    (ASSIGN_USERNAME, 1u32 << 0, b"fragment.assignUsername\0"),
];

const REJECTED_WRAPPERS: &[u32] = &[
    0xcb9f372d, // invokeAfterMsg
    0x3dc4b4f0, // invokeAfterMsgs
    0xda9b0d0d, // invokeWithLayer
    0xc1cd5ea9, // initConnection
    0xbf9459b7, // invokeWithoutUpdates
    0xdd289f8e, // invokeWithBusinessConnection
    0x1df92984, // invokeWithGooglePlayIntegrity
    0xadbb0f94, // invokeWithReCaptcha
    0x0dae54f8, // invokeWithApnsSecret
];

const INVOKE_WITH_MESSAGES_RANGE: u32 = 0x365275f2;
const MESSAGE_RANGE: u32 = 0x0ae30253;
const INVOKE_WITH_TAKEOUT: u32 = 0xaca9fd2e;
const MAX_WRAPPER_DEPTH: u32 = 4;

const VECTOR_CONSTRUCTOR: u32 = 0x1cb5c415;
const INPUT_PEER_SELF: u32 = 0x7da07ec9;
const INPUT_PEER_CHAT: u32 = 0x35a95cb9;
const INPUT_PEER_USER: u32 = 0xdde8a54c;
const INPUT_PEER_CHANNEL: u32 = 0x27bcbbfc;
const INPUT_PEER_USER_FROM_MESSAGE: u32 = 0xa87b0a1c;
const INPUT_PEER_CHANNEL_FROM_MESSAGE: u32 = 0xbd2a0840;
const INPUT_USER_SELF: u32 = 0xf7c1b13f;
const INPUT_USER: u32 = 0xf21158c6;
const INPUT_USER_FROM_MESSAGE: u32 = 0x1da448e2;
const INPUT_CHANNEL: u32 = 0xf35aec28;
const INPUT_CHANNEL_FROM_MESSAGE: u32 = 0x5b934f9d;
const STARS_AMOUNT: u32 = 0xbbb6b4a3;
const STARS_TON_AMOUNT: u32 = 0x74aee3e0;
const INPUT_SAVED_STAR_GIFT_USER: u32 = 0x69279795;
const INPUT_SAVED_STAR_GIFT_SLUG: u32 = 0x2085c238;
const INPUT_SAVED_STAR_GIFT_CHAT: u32 = 0xf101aa7f;

const INPUT_INVOICE_STAR_GIFT: u32 = 0xe8625e92;
const INPUT_INVOICE_STAR_GIFT_RESALE: u32 = 0xe9b0c658;
const INPUT_INVOICE_STAR_GIFT_TRANSFER: u32 = 0x4a5f5bd9;
const INPUT_INVOICE_STAR_GIFT_UPGRADE: u32 = 0x4d818d5d;
const INPUT_INVOICE_PREMIUM_GIFT_STARS: u32 = 0xdabab2ef;

const MAX_NESTED_PEER_DEPTH: u32 = 2;
const MAX_DESCRIBED_GIFTS: u32 = 8;
const MAX_TEXT_LENGTH: usize = 128;

pub const VERDICT_ALLOW: i32 = 0;
pub const VERDICT_CONFIRM: i32 = 1;
pub const VERDICT_REJECT: i32 = 2;

#[repr(i32)]
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum DetailKind {
    Recipient = 1,
    Chat = 2,
    User = 3,
    Bot = 4,
    Stars = 5,
    Grams = 6,
    Gift = 7,
    Form = 8,
    InvoiceHash = 9,
    GiftId = 10,
    Anonymous = 11,
    Upgrade = 12,
    GiftMessage = 13,
    SavedGiftId = 14,
}

const PROTECTED_CONSTRUCTORS: [u32; 50] = [
    TRANSFER_STAR_GIFT,
    UPDATE_STAR_GIFT_PRICE,
    CONVERT_STAR_GIFT,
    UPGRADE_STAR_GIFT,
    GET_STAR_GIFT_WITHDRAWAL_URL,
    WITHDRAW_STAR_GIFT,
    DELETE_STAR_GIFT,
    CRAFT_STAR_GIFT,
    SEND_STARS_FORM,
    SEND_PAYMENT_FORM,
    SEND_PAID_REACTION,
    FULFILL_STARS_SUBSCRIPTION,
    CHANGE_STARS_SUBSCRIPTION,
    SEND_STAR_GIFT_OFFER,
    GET_STARS_REVENUE_WITHDRAWAL_URL,
    ACCEPT_LOGIN_TOKEN,
    EXPORT_AUTHORIZATION,
    RESET_AUTHORIZATIONS,
    RESET_AUTHORIZATION,
    RESET_WEB_AUTHORIZATION,
    RESET_WEB_AUTHORIZATIONS,
    DELETE_ACCOUNT,
    UPDATE_PASSWORD_SETTINGS,
    RESET_PASSWORD,
    CHANGE_PHONE,
    UPDATE_CONNECTED_BOT,
    ACCEPT_AUTHORIZATION,
    EDIT_CREATOR,
    EDIT_ADMIN,
    DELETE_CHANNEL,
    UPDATE_CHANNEL_USERNAME,
    TOGGLE_CHANNEL_USERNAME,
    UPDATE_USERNAME,
    TOGGLE_USERNAME,
    SET_AUTHORIZATION_TTL,
    SEND_TRANSFER,
    EXPORT_SECRET_PHRASE,
    REPLACE_WALLET,
    ENABLE_BACKUP,
    DISABLE_BACKUP,
    TON_CONNECT_SUBMIT_CONNECT_RESULT,
    TON_CONNECT_SUBMIT_RESPONSE,
    SEND_MESSAGE,
    SEND_MEDIA,
    FORWARD_MESSAGES,
    SEND_MULTI_MEDIA,
    SEND_INLINE_BOT_RESULT,
    SEARCH_POSTS,
    SEND_GROUP_CALL_MESSAGE,
    ASSIGN_USERNAME,
];

#[inline]
fn read_u32(data: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ])
}

struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
    valid: bool,
}

impl<'a> Reader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self {
            data,
            pos: 0,
            valid: true,
        }
    }

    fn ok(&self) -> bool {
        self.valid
    }

    fn fail(&mut self) {
        self.valid = false;
    }

    fn require(&mut self, count: usize) -> bool {
        if !self.valid || self.data.len().saturating_sub(self.pos) < count {
            self.valid = false;
            return false;
        }
        true
    }

    fn u32(&mut self) -> u32 {
        if !self.require(4) {
            return 0;
        }
        let v = read_u32(self.data, self.pos);
        self.pos += 4;
        v
    }

    fn i64(&mut self) -> i64 {
        if !self.require(8) {
            return 0;
        }
        let lo = read_u32(self.data, self.pos) as u64;
        let hi = read_u32(self.data, self.pos + 4) as u64;
        self.pos += 8;
        (lo | (hi << 32)) as i64
    }

    fn skip(&mut self, count: usize) {
        if self.require(count) {
            self.pos += count;
        }
    }

    fn skip_vector(&mut self, element_size: usize) {
        if self.u32() != VECTOR_CONSTRUCTOR {
            self.fail();
            return;
        }
        let count = self.u32() as usize;
        if !self.valid || count > (self.data.len() - self.pos) / element_size {
            self.fail();
            return;
        }
        self.pos += count * element_size;
    }

    fn bytes(&mut self) -> Vec<u8> {
        if !self.require(1) {
            return Vec::new();
        }
        let first = self.data[self.pos] as usize;
        let (size, header) = if first == 254 {
            if !self.require(4) {
                return Vec::new();
            }
            let s = (self.data[self.pos + 1] as usize)
                | ((self.data[self.pos + 2] as usize) << 8)
                | ((self.data[self.pos + 3] as usize) << 16);
            (s, 4usize)
        } else if first == 255 {
            self.fail();
            return Vec::new();
        } else {
            (first, 1usize)
        };
        let padded = (header + size + 3) & !3usize;
        if !self.require(padded) {
            return Vec::new();
        }
        let val = self.data[self.pos + header..self.pos + header + size].to_vec();
        self.pos += padded;
        val
    }
}

fn read_peer(reader: &mut Reader, depth: u32) -> Option<i64> {
    let ctor = reader.u32();
    match ctor {
        INPUT_PEER_SELF => {
            if reader.ok() {
                Some(0)
            } else {
                None
            }
        }
        INPUT_PEER_CHAT | INPUT_PEER_USER | INPUT_PEER_CHANNEL => {
            let id = reader.i64();
            if id <= 0 {
                reader.fail();
                return None;
            }
            let did = if ctor == INPUT_PEER_USER { id } else { -id };
            if ctor != INPUT_PEER_CHAT {
                reader.skip(8);
            }
            if reader.ok() { Some(did) } else { None }
        }
        INPUT_PEER_USER_FROM_MESSAGE | INPUT_PEER_CHANNEL_FROM_MESSAGE => {
            if depth >= MAX_NESTED_PEER_DEPTH {
                reader.fail();
                return None;
            }
            let _ = read_peer(reader, depth + 1);
            reader.skip(4);
            let id = reader.i64();
            if id <= 0 {
                reader.fail();
                return None;
            }
            let did = if ctor == INPUT_PEER_USER_FROM_MESSAGE {
                id
            } else {
                -id
            };
            if reader.ok() { Some(did) } else { None }
        }
        _ => {
            reader.fail();
            None
        }
    }
}

fn read_user(reader: &mut Reader) -> Option<i64> {
    match reader.u32() {
        INPUT_USER_SELF => {
            if reader.ok() { Some(0) } else { None }
        }
        INPUT_USER => {
            let uid = reader.i64();
            if uid <= 0 {
                reader.fail();
                return None;
            }
            reader.skip(8);
            if reader.ok() { Some(uid) } else { None }
        }
        INPUT_USER_FROM_MESSAGE => {
            let _ = read_peer(reader, 1);
            reader.skip(4);
            let uid = reader.i64();
            if uid <= 0 {
                reader.fail();
                return None;
            }
            if reader.ok() { Some(uid) } else { None }
        }
        _ => {
            reader.fail();
            None
        }
    }
}

fn read_channel(reader: &mut Reader) -> Option<i64> {
    match reader.u32() {
        INPUT_CHANNEL => {
            let id = reader.i64();
            if id <= 0 {
                reader.fail();
                return None;
            }
            reader.skip(8);
            if reader.ok() { Some(-id) } else { None }
        }
        INPUT_CHANNEL_FROM_MESSAGE => {
            let _ = read_peer(reader, 1);
            reader.skip(4);
            let id = reader.i64();
            if id <= 0 {
                reader.fail();
                return None;
            }
            if reader.ok() { Some(-id) } else { None }
        }
        _ => {
            reader.fail();
            None
        }
    }
}

fn add_peer(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>, kind: DetailKind) {
    if let Some(did) = read_peer(reader, 0) {
        details.push((kind, did, Vec::new()));
    }
}

fn add_user(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>, kind: DetailKind) {
    if let Some(uid) = read_user(reader) {
        details.push((kind, uid, Vec::new()));
    }
}

fn add_channel(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>) {
    if let Some(did) = read_channel(reader) {
        details.push((DetailKind::Chat, did, Vec::new()));
    }
}

fn add_amount(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>) {
    let ctor = reader.u32();
    let amount = reader.i64();
    if ctor == STARS_AMOUNT {
        reader.skip(4);
        if reader.ok() {
            details.push((DetailKind::Stars, amount, Vec::new()));
        }
    } else if ctor == STARS_TON_AMOUNT {
        if reader.ok() {
            details.push((DetailKind::Grams, amount, Vec::new()));
        }
    } else {
        reader.fail();
    }
}

fn add_gift_slug(details: &mut Vec<(DetailKind, i64, Vec<u8>)>, slug: Vec<u8>) {
    if !slug.is_empty() && slug.len() <= MAX_TEXT_LENGTH {
        details.push((DetailKind::Gift, 0, slug));
    }
}

fn add_saved_gift(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>) {
    match reader.u32() {
        INPUT_SAVED_STAR_GIFT_USER => {
            let msg_id = reader.u32() as i64;
            details.push((DetailKind::GiftMessage, msg_id, Vec::new()));
        }
        INPUT_SAVED_STAR_GIFT_SLUG => {
            let slug = reader.bytes();
            if reader.ok() {
                add_gift_slug(details, slug);
            }
        }
        INPUT_SAVED_STAR_GIFT_CHAT => {
            add_peer(reader, details, DetailKind::Chat);
            let saved_id = reader.i64();
            details.push((DetailKind::SavedGiftId, saved_id, Vec::new()));
        }
        _ => reader.fail(),
    }
}

fn add_invoice(reader: &mut Reader, details: &mut Vec<(DetailKind, i64, Vec<u8>)>) {
    match reader.u32() {
        INPUT_INVOICE_STAR_GIFT => {
            let flags = reader.u32();
            add_peer(reader, details, DetailKind::Recipient);
            let gift_id = reader.i64();
            details.push((DetailKind::GiftId, gift_id, Vec::new()));
            details.push((DetailKind::Anonymous, i64::from((flags & 1) != 0), Vec::new()));
            details.push((DetailKind::Upgrade, i64::from((flags & 4) != 0), Vec::new()));
        }
        INPUT_INVOICE_STAR_GIFT_RESALE => {
            let flags = reader.u32();
            let slug = reader.bytes();
            add_gift_slug(details, slug);
            add_peer(reader, details, DetailKind::Recipient);
            details.push((DetailKind::Anonymous, i64::from((flags & 4) == 0), Vec::new()));
        }
        INPUT_INVOICE_STAR_GIFT_TRANSFER => {
            add_saved_gift(reader, details);
            add_peer(reader, details, DetailKind::Recipient);
        }
        INPUT_INVOICE_STAR_GIFT_UPGRADE => {
            reader.skip(4);
            add_saved_gift(reader, details);
        }
        INPUT_INVOICE_PREMIUM_GIFT_STARS => {
            reader.skip(4);
            add_user(reader, details, DetailKind::Recipient);
        }
        _ => {}
    }
}

pub fn classify(data: &[u8]) -> (i32, u32, u32) {
    let mut offset = 0usize;
    for _depth in 0..=MAX_WRAPPER_DEPTH {
        if data.len().saturating_sub(offset) < 4 {
            return (VERDICT_REJECT, 0, offset as u32);
        }
        let ctor = read_u32(data, offset);
        if ctor == INVOKE_WITH_MESSAGES_RANGE {
            if data.len().saturating_sub(offset) < 16 || read_u32(data, offset + 4) != MESSAGE_RANGE {
                return (VERDICT_REJECT, ctor, offset as u32);
            }
            offset += 16;
            continue;
        }
        if ctor == INVOKE_WITH_TAKEOUT {
            if data.len().saturating_sub(offset) < 12 {
                return (VERDICT_REJECT, ctor, offset as u32);
            }
            offset += 12;
            continue;
        }
        if REJECTED_WRAPPERS.contains(&ctor) {
            return (VERDICT_REJECT, ctor, offset as u32);
        }
        for &(c, _) in CONFIRM_REQUIRED {
            if c == ctor {
                return (VERDICT_CONFIRM, ctor, offset as u32);
            }
        }
        for &(c, flags_mask, _) in FLAGGED_REQUESTS {
            if c == ctor {
                if data.len().saturating_sub(offset) < 8 {
                    return (VERDICT_REJECT, ctor, offset as u32);
                }
                if (read_u32(data, offset + 4) & flags_mask) != 0 {
                    return (VERDICT_CONFIRM, ctor, offset as u32);
                }
                break;
            }
        }
        return (VERDICT_ALLOW, ctor, offset as u32);
    }
    (VERDICT_REJECT, 0, offset as u32)
}

pub fn describe(data: &[u8], ctor: u32) -> Vec<(DetailKind, i64, Vec<u8>)> {
    let mut details = Vec::new();
    let mut reader = Reader::new(data);
    if reader.u32() != ctor {
        return details;
    }
    match ctor {
        SEND_STARS_FORM => {
            let form_id = reader.i64();
            details.push((DetailKind::Form, form_id, Vec::new()));
            if reader.ok() && data.len() >= 12 {
                let digest: [u8; 32] = Sha256::digest(&data[12..]).into();
                const HEX: &[u8; 16] = b"0123456789ABCDEF";
                let mut hash = Vec::with_capacity(64);
                for b in digest {
                    hash.push(HEX[(b >> 4) as usize]);
                    hash.push(HEX[(b & 15) as usize]);
                }
                details.push((DetailKind::InvoiceHash, 0, hash));
                add_invoice(&mut reader, &mut details);
            }
        }
        SEND_PAYMENT_FORM => {
            reader.skip(4);
            reader.skip(8);
            add_invoice(&mut reader, &mut details);
        }
        TRANSFER_STAR_GIFT => {
            add_saved_gift(&mut reader, &mut details);
            add_peer(&mut reader, &mut details, DetailKind::Recipient);
        }
        UPDATE_STAR_GIFT_PRICE => {
            add_saved_gift(&mut reader, &mut details);
            add_amount(&mut reader, &mut details);
        }
        CONVERT_STAR_GIFT | DELETE_STAR_GIFT => {
            add_saved_gift(&mut reader, &mut details);
        }
        UPGRADE_STAR_GIFT | GET_STAR_GIFT_WITHDRAWAL_URL | WITHDRAW_STAR_GIFT => {
            reader.skip(4);
            add_saved_gift(&mut reader, &mut details);
        }
        CRAFT_STAR_GIFT => {
            if reader.u32() == VECTOR_CONSTRUCTOR {
                let count = reader.u32();
                let mut i = 0;
                while i < count && i < MAX_DESCRIBED_GIFTS && reader.ok() {
                    add_saved_gift(&mut reader, &mut details);
                    i += 1;
                }
            }
        }
        SEND_PAID_REACTION => {
            reader.skip(4);
            add_peer(&mut reader, &mut details, DetailKind::Recipient);
            reader.skip(4);
            let count = reader.u32() as i64;
            if reader.ok() {
                details.push((DetailKind::Stars, count, Vec::new()));
            }
        }
        SEND_STAR_GIFT_OFFER => {
            reader.skip(4);
            add_peer(&mut reader, &mut details, DetailKind::Recipient);
            let slug = reader.bytes();
            if reader.ok() {
                add_gift_slug(&mut details, slug);
                add_amount(&mut reader, &mut details);
            }
        }
        SEND_MESSAGE | SEND_MEDIA | SEND_MULTI_MEDIA | SEND_INLINE_BOT_RESULT => {
            reader.skip(4);
            add_peer(&mut reader, &mut details, DetailKind::Recipient);
        }
        ASSIGN_USERNAME => {
            let flags = reader.u32();
            if (flags & (1u32 << 0)) != 0 {
                add_peer(&mut reader, &mut details, DetailKind::Recipient);
            }
        }
        FORWARD_MESSAGES => {
            reader.skip(4);
            let _ = read_peer(&mut reader, 0);
            reader.skip_vector(4);
            reader.skip_vector(8);
            add_peer(&mut reader, &mut details, DetailKind::Recipient);
        }
        EDIT_CREATOR => {
            add_channel(&mut reader, &mut details);
            add_user(&mut reader, &mut details, DetailKind::User);
        }
        EDIT_ADMIN => {
            reader.skip(4);
            add_channel(&mut reader, &mut details);
            add_user(&mut reader, &mut details, DetailKind::User);
        }
        DELETE_CHANNEL | UPDATE_CHANNEL_USERNAME | TOGGLE_CHANNEL_USERNAME => {
            add_channel(&mut reader, &mut details);
        }
        UPDATE_CONNECTED_BOT => {
            let flags = reader.u32();
            if (flags & 1) != 0 {
                reader.skip(8);
            }
            add_user(&mut reader, &mut details, DetailKind::Bot);
        }
        SEND_TRANSFER => {
            let flags = reader.u32();
            let _ = reader.bytes();
            if (flags & 1) != 0 {
                let _ = reader.bytes();
            }
            add_user(&mut reader, &mut details, DetailKind::Recipient);
        }
        GET_STARS_REVENUE_WITHDRAWAL_URL => {
            let flags = reader.u32();
            add_peer(&mut reader, &mut details, DetailKind::Chat);
            if (flags & 2) != 0 {
                let amount = reader.i64();
                if reader.ok() {
                    let kind = if (flags & 1) != 0 {
                        DetailKind::Grams
                    } else {
                        DetailKind::Stars
                    };
                    details.push((kind, amount, Vec::new()));
                }
            }
        }
        _ => {}
    }
    if !reader.ok() {
        details.clear();
    }
    details
}

pub fn method_name(ctor: u32) -> Option<&'static [u8]> {
    for &(c, name) in CONFIRM_REQUIRED {
        if c == ctor {
            return Some(name);
        }
    }
    for &(c, _, name) in FLAGGED_REQUESTS {
        if c == ctor {
            return Some(name);
        }
    }
    None
}

pub fn protected_constructors() -> &'static [u32] {
    &PROTECTED_CONSTRUCTORS
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn notrusted_srp_classify(
    data: *const u8,
    length: u32,
    out_verdict: *mut i32,
    out_ctor: *mut u32,
    out_offset: *mut u32,
) {
    let (v, c, o) = if data.is_null() {
        (VERDICT_REJECT, 0, 0)
    } else {
        let slice = core::slice::from_raw_parts(data, length as usize);
        classify(slice)
    };
    if !out_verdict.is_null() {
        *out_verdict = v;
    }
    if !out_ctor.is_null() {
        *out_ctor = c;
    }
    if !out_offset.is_null() {
        *out_offset = o;
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn notrusted_srp_describe(
    data: *const u8,
    length: u32,
    ctor: u32,
    ctx: *mut c_void,
    cb: extern "C" fn(*mut c_void, i32, i64, *const u8, usize),
) {
    if data.is_null() {
        return;
    }
    let slice = core::slice::from_raw_parts(data, length as usize);
    for (kind, value, text) in describe(slice, ctor) {
        cb(ctx, kind as i32, value, text.as_ptr(), text.len());
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn notrusted_srp_protected_constructors(out_len: *mut usize) -> *const u32 {
    if !out_len.is_null() {
        *out_len = PROTECTED_CONSTRUCTORS.len();
    }
    PROTECTED_CONSTRUCTORS.as_ptr()
}

#[unsafe(no_mangle)]
pub extern "C" fn notrusted_srp_method_name(ctor: u32) -> *const c_char {
    match method_name(ctor) {
        Some(bytes) => bytes.as_ptr() as *const c_char,
        None => core::ptr::null(),
    }
}
