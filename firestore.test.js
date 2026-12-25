const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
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
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users are denied all access", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .set({
        title: "Hello",
        preview: "",
        pinned: false,
        messageCount: 0,
        language: "auto",
        createdAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
  );
});

test("Owner can create/update preferences and create/list/update/delete conversations & messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      preferredLanguage: "auto",
      autoSpeak: false,
      responseStyle: "balanced",
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredLanguage: "ne",
      autoSpeak: true,
      updatedAt: updated,
    })
  );

  const convRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("conversations")
    .doc("conv_1");

  await assertSucceeds(
    convRef.set({
      title: "Nepali greetings",
      preview: "Namaste Alija",
      pinned: false,
      messageCount: 0,
      language: "ne",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject extra `id` field matching @DocumentId exclusion
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_bad")
      .set({
        id: "conv_bad",
        title: "Invalid",
        preview: "",
        pinned: false,
        messageCount: 0,
        language: "auto",
        createdAt: created,
        updatedAt: created,
      })
  );

  // List query mirrors Kotlin repository
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .orderBy("updatedAt", "desc")
      .get()
  );

  // Add user message
  await assertSucceeds(
    convRef.collection("messages").doc("msg_1").set({
      conversationId: "conv_1",
      role: "user",
      content: "Namaste Alija!",
      hasAttachment: false,
      createdAt: created,
    })
  );

  // Add assistant message with sources and modelUsed
  await assertSucceeds(
    convRef.collection("messages").doc("msg_2").set({
      conversationId: "conv_1",
      role: "assistant",
      content: "Namaste! How can I help you today?",
      hasAttachment: false,
      sourceLinks: ["https://example.com"],
      sourceTitles: ["Example"],
      modelUsed: "gemini-4-hydrogen",
      createdAt: updated,
    })
  );

  // Update conversation preview and count
  await assertSucceeds(
    convRef.update({
      preview: "Namaste! How can I help you today?",
      messageCount: 2,
      updatedAt: updated,
    })
  );

  // Reject future timestamp
  await assertFails(
    convRef.collection("messages").doc("msg_future").set({
      conversationId: "conv_1",
      role: "user",
      content: "Future",
      hasAttachment: false,
      createdAt: new Date(Date.now() + 60000),
    })
  );

  // Reject immutable createdAt modification
  await assertFails(
    convRef.update({
      createdAt: updated,
      updatedAt: updated,
    })
  );
});

test("Cross-user isolation prevents reading or writing another user's chats", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("conversations")
      .doc("bob_conv")
      .set({
        title: "Private",
        preview: "Secret",
        pinned: false,
        messageCount: 1,
        language: "en",
        createdAt: new Date(Date.now() - 10000),
        updatedAt: new Date(Date.now() - 10000),
      });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("conversations")
      .get()
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("conversations")
      .doc("bob_conv")
      .update({
        title: "Hijacked",
        updatedAt: new Date(Date.now() - 1000),
      })
  );
});
