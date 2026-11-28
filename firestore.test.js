const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validCreatePayload(uid) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Zero-Bias 50/50 Pace Matrix #1",
    strategyTag: "ZERO-BIAS 50/50 EDGE",
    engineMode: "MIXED_SGC_CROSS",
    legCount: 3,
    legsSummary: [
      "[NBA] BOS @ NYK • BOS -3.5 (61.5%)",
      "[NFL] BUF @ KC • Over 47.5 (59.8%)",
      "[NCAAB] DUKE @ UNC • UNC +2.5 (60.2%)",
    ],
    sportsBadges: ["NBA", "NFL", "NCAAB"],
    allocatedUnits: 10.0,
    combinedMultiplier: 6.96,
    modelProjectedHitPct: 22.8,
    sniperVerified: false,
    outcomeStatus: "PENDING",
    netUnitsResult: 0.0,
    roiPct: 0.0,
    createdAt: now,
    updatedAt: now,
  };
}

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

test("Unauthenticated user: denied read, list, and write on combo_history", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("combo_history").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("combo_history")
      .doc("rec_1")
      .set(validCreatePayload(ALICE_UID))
  );
});

test("Authenticated owner: valid Kotlin create, list, settle update, and terminal state lock", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const colRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("combo_history");

  // 1. List on empty user subcollection succeeds
  await assertSucceeds(colRef.get());

  // 2. Create valid PENDING combo record (no @DocumentId `id` field)
  await assertSucceeds(colRef.doc("rec_1").set(validCreatePayload(ALICE_UID)));

  // 3. Reject extra `@DocumentId` `id` or ghost field on create
  await assertFails(
    colRef.doc("rec_bad_id").set({
      ...validCreatePayload(ALICE_UID),
      id: "rec_bad_id",
    })
  );
  await assertFails(
    colRef.doc("rec_ghost").set({
      ...validCreatePayload(ALICE_UID),
      ghostAdminFlag: true,
    })
  );

  // 4. Reject future timestamp spoofing
  await assertFails(
    colRef.doc("rec_future").set({
      ...validCreatePayload(ALICE_UID),
      createdAt: new Date(Date.now() + 120000),
    })
  );

  // 5. Settle PENDING -> WON via exact Kotlin partial update payload
  await assertSucceeds(
    colRef.doc("rec_1").update({
      outcomeStatus: "WON",
      netUnitsResult: 59.6,
      roiPct: 596.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // 6. Terminal state lock: once WON, cannot flip to LOST or mutate again
  await assertFails(
    colRef.doc("rec_1").update({
      outcomeStatus: "LOST",
      netUnitsResult: -10.0,
      roiPct: -100.0,
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // 7. Owner can delete record
  await assertSucceeds(colRef.doc("rec_1").delete());
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice's combo_history", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("combo_history")
      .doc("rec_alice")
      .set(validCreatePayload(ALICE_UID))
  );

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const aliceColFromBob = bobDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("combo_history");

  await assertFails(aliceColFromBob.get());
  await assertFails(aliceColFromBob.doc("rec_alice").get());
  await assertFails(
    aliceColFromBob.doc("rec_alice").update({
      outcomeStatus: "LOST",
      netUnitsResult: -10.0,
      roiPct: -100.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(aliceColFromBob.doc("rec_alice").delete());
});
