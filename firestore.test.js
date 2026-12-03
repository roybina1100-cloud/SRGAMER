const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";
const ADMIN_EMAIL = "roybina1100@gmail.com";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated requests are denied across users and licenses", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("licenses").doc("SR-1111-2222-3333-4444").get());
  await assertFails(unauthDb.collection("licenses").get());
});

test("User config create and partial update succeed for owner and fail for others", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const pastTs = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      region: "IND",
      botCount: 8,
      guildId: "3057112074",
      proxyMode: "AUTO",
      customProxy: "",
      autoFallback: true,
      maintenanceEnabled: false,
      telegramChannelUrl: "",
      maintenanceMessage: "Scheduled update",
      createdAt: pastTs,
      updatedAt: pastTs,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      region: "BD",
      proxyMode: "CUSTOM",
      customProxy: "45.77.55.12:8080",
      maintenanceEnabled: true,
      telegramChannelUrl: "enc1:tg_encrypted_payload",
      maintenanceMessage: "enc1:maint_msg_payload",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Bob cannot read or modify Alice's config
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      region: "IND",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("License key lifecycle: owner creates, client binds up to maxDevices, only admin/owner resets or deletes", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv
    .authenticatedContext("admin_uid_999", { email: ADMIN_EMAIL, email_verified: true })
    .firestore();

  const keyId = "SR-AB12-CD34-EF56-GH78";
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("licenses").doc(keyId).set({
      ownerId: ALICE_UID,
      maxDevices: 1,
      durationMinutes: 5,
      firstActivatedAtMs: 0,
      expiresAtMs: 0,
      boundDevices: [],
      revoked: false,
      note: "VIP",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Scoped owner list succeeds; unfiltered list for non-admin fails
  await assertSucceeds(aliceDb.collection("licenses").where("ownerId", "==", ALICE_UID).get());
  await assertFails(bobDb.collection("licenses").get());

  // Bob looks up key by exact ID and binds 1st device
  await assertSucceeds(bobDb.collection("licenses").doc(keyId).get());
  await assertSucceeds(
    bobDb.collection("licenses").doc(keyId).update({
      boundDevices: ["android-dev-1"],
      firstActivatedAtMs: 1700000000000,
      expiresAtMs: 1700000300000,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Bob cannot exceed maxDevices=1 or wipe boundDevices or delete the key
  await assertFails(
    bobDb.collection("licenses").doc(keyId).update({
      boundDevices: ["android-dev-1", "android-dev-2"],
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    bobDb.collection("licenses").doc(keyId).update({
      boundDevices: [],
      firstActivatedAtMs: 0,
      expiresAtMs: 0,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(bobDb.collection("licenses").doc(keyId).delete());

  // Admin can reset boundDevices & expiry without deleting, and admin can list/delete
  await assertSucceeds(
    adminDb.collection("licenses").doc(keyId).update({
      boundDevices: [],
      firstActivatedAtMs: 0,
      expiresAtMs: 0,
      revoked: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(adminDb.collection("licenses").get());
  await assertSucceeds(adminDb.collection("licenses").doc(keyId).delete());
});

test("Shadow fields and spoofed unverified admin email are rejected", async () => {
  const spoofedAdminDb = testEnv
    .authenticatedContext("spoof_uid", { email: ADMIN_EMAIL, email_verified: false })
    .firestore();

  await assertFails(spoofedAdminDb.collection("licenses").get());

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 1000);
  await assertFails(
    aliceDb.collection("licenses").doc("SR-BAD1-BAD2-BAD3-BAD4").set({
      ownerId: ALICE_UID,
      maxDevices: 1,
      durationMinutes: 1,
      firstActivatedAtMs: 0,
      expiresAtMs: 0,
      boundDevices: [],
      revoked: false,
      note: "bad",
      ghostAdmin: true,
      createdAt: past,
      updatedAt: past,
    })
  );
});

test("Encrypted vault modules allow owner/admin sync and reject unauthenticated or foreign edits", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 2000);
  const slotId = "v_1234567890abcdef";

  await assertFails(unauthDb.collection("vault_modules").doc(slotId).get());

  await assertSucceeds(
    aliceDb.collection("vault_modules").doc(slotId).set({
      ownerId: ALICE_UID,
      encryptedName: "enc1:main_py",
      encryptedPayload: "enc1:ciphertext",
      sizeBytes: 15,
      deleted: false,
      createdAt: past,
      updatedAt: past,
    })
  );

  await assertSucceeds(aliceDb.collection("vault_modules").where("ownerId", "==", ALICE_UID).get());
  await assertFails(bobDb.collection("vault_modules").get());
  await assertFails(
    bobDb.collection("vault_modules").doc(slotId).update({
      encryptedPayload: "enc1:tampered",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(
    aliceDb.collection("vault_modules").doc(slotId).update({
      encryptedPayload: "enc1:updated_ciphertext",
      sizeBytes: 23,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});
