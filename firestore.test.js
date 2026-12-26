const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE = "alice_uid_001";
const BOB = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(msAgo = 2000) {
  return new Date(Date.now() - msAgo);
}

function futureDate(msAhead = 60000) {
  return new Date(Date.now() + msAhead);
}

function makeDevice(uid, overrides = {}) {
  const ts = pastDate(5000);
  return {
    userId: uid,
    nodeLabel: "RoadEye Node 01",
    platform: "android",
    appVersion: "1.0",
    lastSeenAtMs: 1735000120000,
    createdAtMs: 1735000000000,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makeVehicle(uid, deviceId, overrides = {}) {
  const ts = pastDate(5000);
  return {
    userId: uid,
    deviceId,
    obdDeviceName: "OBDLink LX",
    obdDeviceAddress: "AA:BB:CC:11:22:33",
    protocol: "ISO 15765-4 (CAN 11/500)",
    lastConnectedAtMs: 1735000120000,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makeTrip(uid, deviceId, vehicleId, overrides = {}) {
  const ts = pastDate(5000);
  const base = {
    userId: uid,
    deviceId,
    sessionLabel: "Morning Commute",
    startedAtMs: 1735000000000,
    endedAtMs: 1735000120000,
    durationSec: 120.0,
    sampleCount: 2400,
    averageSpeedKmh: 46.5,
    maxSpeedKmh: 78.2,
    estimatedDistanceKm: 1.55,
    minAltitudeM: 890.0,
    maxAltitudeM: 915.4,
    maxAltitudeChangeM: 25.4,
    totalElevationGainM: 28.0,
    netAltitudeChangeM: 12.1,
    altitudeSource: "Barometer",
    pressureMinHpa: 908.2,
    pressureMaxHpa: 911.0,
    totalRoadNoiseExposureDbSec: 420.5,
    totalNoiseEnergyDosage: 0.0154,
    noiseExposureIndexPct: 34.2,
    equivalentNoiseDbfs: -31.8,
    peakNoiseDbfs: -14.2,
    elevatedNoiseDurationSec: 18.0,
    hasAudioSamples: true,
    averageRoadScore: 84,
    worstSurfaceClass: "ROUGH",
    peakVibrationRms: 2.65,
    impactCount: 2,
    peakLateralG: 0.41,
    peakLongitudinalG: 0.72,
    obd2Connected: Boolean(vehicleId),
    averageRpm: 2280,
    peakRpm: 4120,
    maxCoolantTempC: 91,
    averageStreamHz: 20.0,
    createdAt: ts,
    updatedAt: ts,
  };
  if (vehicleId) base.vehicleId = vehicleId;
  return { ...base, ...overrides };
}

function makeEvent(uid, tripId, deviceId, overrides = {}) {
  const ts = pastDate(5000);
  return {
    userId: uid,
    tripId,
    deviceId,
    eventType: "POTHOLE_IMPACT",
    severity: "WARNING",
    component: "SUSPENSION_Z",
    detail: "7.4 m/s2 vertical impact",
    speedKmh: 54,
    decelerationG: 0.0,
    verticalAccelMps2: 7.4,
    vibrationRms: 2.65,
    roadScore: 48,
    lat: 13.134,
    lng: 77.962,
    detectedAtMs: 1735000060000,
    acknowledged: false,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makeFrame(uid, tripId, deviceId, overrides = {}) {
  return {
    userId: uid,
    tripId,
    deviceId,
    seq: 42,
    timestampMs: 1735000050000,
    speedKmh: 54,
    rpm: 2450,
    throttlePos: 22.5,
    coolantTempC: 89,
    lat: 13.134,
    lng: 77.962,
    altitudeM: 902.3,
    pressureHpa: 910.4,
    audioRmsDbfs: -32.4,
    roadScore: 71,
    surfaceClass: "ROUGH",
    vibrationRms: 1.94,
    accelX: 0.25,
    accelY: 9.75,
    accelZ: -0.35,
    createdAt: pastDate(5000),
    ...overrides,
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

test("Unauthenticated users cannot read or write any relational collection", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  const base = db.collection("users").doc(ALICE);
  await assertFails(base.collection("devices").get());
  await assertFails(base.collection("vehicles").get());
  await assertFails(base.collection("trips").get());
  await assertFails(base.collection("safety_events").get());
  await assertFails(base.collection("telemetry_frames").get());
  await assertFails(base.collection("devices").doc("node_01").set(makeDevice(ALICE)));
});

test("Owner atomic WriteBatch creates all 5 linked relational tables and satisfies existsAfter FKs", async () => {
  const db = testEnv.authenticatedContext(ALICE).firestore();
  const userRef = db.collection("users").doc(ALICE);
  const deviceId = "RoadEye_Node_01";
  const vehicleId = "veh_obdlink_lx";
  const tripId = "trip_RoadEye_Node_01_1735000000000_1735000120000";
  const eventId = "ev_pot_1735000060000";
  const frameId = "fr_42_1735000050000";

  const batch = db.batch();
  batch.set(userRef.collection("devices").doc(deviceId), makeDevice(ALICE));
  batch.set(userRef.collection("vehicles").doc(vehicleId), makeVehicle(ALICE, deviceId));
  batch.set(userRef.collection("trips").doc(tripId), makeTrip(ALICE, deviceId, vehicleId));
  batch.set(userRef.collection("safety_events").doc(eventId), makeEvent(ALICE, tripId, deviceId));
  batch.set(userRef.collection("telemetry_frames").doc(frameId), makeFrame(ALICE, tripId, deviceId));

  await assertSucceeds(batch.commit());

  // Scoped list queries matching Kotlin repository
  await assertSucceeds(userRef.collection("devices").get());
  await assertSucceeds(userRef.collection("vehicles").get());
  await assertSucceeds(userRef.collection("trips").orderBy("startedAtMs", "desc").limit(30).get());
  await assertSucceeds(userRef.collection("safety_events").where("tripId", "==", tripId).get());
  await assertSucceeds(userRef.collection("telemetry_frames").where("tripId", "==", tripId).get());
});

test("Trip without optional vehicleId succeeds when vehicleId key is omitted", async () => {
  const db = testEnv.authenticatedContext(ALICE).firestore();
  const userRef = db.collection("users").doc(ALICE);
  const deviceId = "node_gnss_only";
  const tripId = "trip_gnss_only_1";

  const batch = db.batch();
  batch.set(userRef.collection("devices").doc(deviceId), makeDevice(ALICE));
  batch.set(userRef.collection("trips").doc(tripId), makeTrip(ALICE, deviceId, null));
  await assertSucceeds(batch.commit());

  // Explicit null vehicleId must fail
  await assertFails(
    userRef.collection("trips").doc("trip_null_veh").set(makeTrip(ALICE, deviceId, null, { vehicleId: null }))
  );
});

test("Orphaned FK writes are denied by existsAfter rules", async () => {
  const db = testEnv.authenticatedContext(ALICE).firestore();
  const userRef = db.collection("users").doc(ALICE);

  await assertFails(userRef.collection("vehicles").doc("veh_orphan").set(makeVehicle(ALICE, "missing_device")));
  await assertFails(userRef.collection("trips").doc("trip_orphan").set(makeTrip(ALICE, "missing_device", null)));
  await assertFails(userRef.collection("safety_events").doc("ev_orphan").set(makeEvent(ALICE, "missing_trip", "missing_device")));
  await assertFails(userRef.collection("telemetry_frames").doc("fr_orphan").set(makeFrame(ALICE, "missing_trip", "missing_device")));
});

test("Cross-user reads, list queries, writes, and deletes are strictly denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminUserRef = ctx.firestore().collection("users").doc(BOB);
    await adminUserRef.collection("devices").doc("bob_dev").set(makeDevice(BOB));
    await adminUserRef.collection("trips").doc("bob_trip").set(makeTrip(BOB, "bob_dev", null));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobRef = aliceDb.collection("users").doc(BOB);
  await assertFails(bobRef.collection("devices").doc("bob_dev").get());
  await assertFails(bobRef.collection("trips").get());
  await assertFails(bobRef.collection("trips").doc("bob_trip").delete());
  await assertFails(bobRef.collection("devices").doc("spoof").set(makeDevice(ALICE)));
});

test("Shadow fields, invalid enums, future timestamps, @DocumentId id keys, and immutable edits are rejected", async () => {
  const db = testEnv.authenticatedContext(ALICE).firestore();
  const userRef = db.collection("users").doc(ALICE);
  const deviceId = "dev_sec";
  const tripId = "trip_sec";
  const eventId = "ev_sec";
  const frameId = "fr_sec";

  const batch = db.batch();
  batch.set(userRef.collection("devices").doc(deviceId), makeDevice(ALICE));
  batch.set(userRef.collection("trips").doc(tripId), makeTrip(ALICE, deviceId, null));
  batch.set(userRef.collection("safety_events").doc(eventId), makeEvent(ALICE, tripId, deviceId));
  batch.set(userRef.collection("telemetry_frames").doc(frameId), makeFrame(ALICE, tripId, deviceId));
  await assertSucceeds(batch.commit());

  // Shadow/ghost field rejected
  await assertFails(
    userRef.collection("devices").doc("dev_ghost").set(makeDevice(ALICE, { isAdmin: true }))
  );

  // @DocumentId `id` key rejected
  await assertFails(
    userRef.collection("devices").doc("dev_with_id").set(makeDevice(ALICE, { id: "dev_with_id" }))
  );

  // Future timestamp rejected
  await assertFails(
    userRef.collection("devices").doc("dev_future").set(makeDevice(ALICE, { updatedAt: futureDate() }))
  );

  // Invalid safety_event enum rejected
  await assertFails(
    userRef.collection("safety_events").doc("ev_bad").set(makeEvent(ALICE, tripId, deviceId, { eventType: "UNKNOWN_TYPE" }))
  );

  // Invalid document ID poisoning rejected
  await assertFails(
    userRef.collection("devices").doc("bad.id.with.dots").set(makeDevice(ALICE))
  );

  // Valid partial update on device & safety_event succeeds
  await assertSucceeds(
    userRef.collection("devices").doc(deviceId).update({
      lastSeenAtMs: 1735000999000,
      updatedAt: pastDate(1000),
    })
  );
  await assertSucceeds(
    userRef.collection("safety_events").doc(eventId).update({
      acknowledged: true,
      updatedAt: pastDate(1000),
    })
  );

  // Immutable createdAt mutation fails
  await assertFails(
    userRef.collection("devices").doc(deviceId).update({
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );

  // Immutable telemetry frame update fails
  await assertFails(
    userRef.collection("telemetry_frames").doc(frameId).update({ speedKmh: 99 })
  );
});

test("Owner can cascade-delete trip, safety_events, and telemetry_frames in a WriteBatch", async () => {
  const db = testEnv.authenticatedContext(ALICE).firestore();
  const userRef = db.collection("users").doc(ALICE);
  const deviceId = "dev_del";
  const tripId = "trip_del";
  const eventId = "ev_del";
  const frameId = "fr_del";

  const createBatch = db.batch();
  createBatch.set(userRef.collection("devices").doc(deviceId), makeDevice(ALICE));
  createBatch.set(userRef.collection("trips").doc(tripId), makeTrip(ALICE, deviceId, null));
  createBatch.set(userRef.collection("safety_events").doc(eventId), makeEvent(ALICE, tripId, deviceId));
  createBatch.set(userRef.collection("telemetry_frames").doc(frameId), makeFrame(ALICE, tripId, deviceId));
  await assertSucceeds(createBatch.commit());

  const delBatch = db.batch();
  delBatch.delete(userRef.collection("safety_events").doc(eventId));
  delBatch.delete(userRef.collection("telemetry_frames").doc(frameId));
  delBatch.delete(userRef.collection("trips").doc(tripId));
  await assertSucceeds(delBatch.commit());
});

function makeHazard(uid, overrides = {}) {
  const ts = pastDate(5000);
  return {
    hazardType: "POTHOLE_IMPACT",
    severity: "WARNING",
    cellId: "cell_1313_7796",
    latBucket: 26268,
    lngBucket: 155924,
    lat: 13.134,
    lng: 77.962,
    reportCount: 1,
    reporterUids: [uid],
    createdByUid: uid,
    lastReportedAtMs: 1735000060000,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

test("Community hazards: unauthenticated denied; multi-driver confirmation increments unique count once", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();
  const hazardId = "hz_pothole_26268_155924";

  await assertFails(unauthDb.collection("community_hazards").where("cellId", "in", ["cell_1313_7796"]).get());
  await assertFails(unauthDb.collection("community_hazards").doc(hazardId).set(makeHazard(ALICE)));

  // Alice creates bucket with count 1
  await assertSucceeds(aliceDb.collection("community_hazards").doc(hazardId).set(makeHazard(ALICE)));

  // Spatial cell query matching Kotlin repository succeeds for signed-in Bob
  await assertSucceeds(
    bobDb.collection("community_hazards").where("cellId", "in", ["cell_1313_7796", "cell_1313_7797"]).get()
  );

  // Bob confirms same location -> count 2 and reporterUids append
  await assertSucceeds(
    bobDb.collection("community_hazards").doc(hazardId).update({
      reportCount: 2,
      reporterUids: [ALICE, BOB],
      lastReportedAtMs: 1735000160000,
      updatedAt: pastDate(1000),
    })
  );

  // Bob cannot inflate reportCount again without a new unique UID
  await assertFails(
    bobDb.collection("community_hazards").doc(hazardId).update({
      reportCount: 3,
      reporterUids: [ALICE, BOB],
      lastReportedAtMs: 1735000190000,
      updatedAt: pastDate(500),
    })
  );

  // Bob cannot strip Alice from reporterUids or delete Alice's bucket
  await assertFails(
    bobDb.collection("community_hazards").doc(hazardId).update({
      reportCount: 2,
      reporterUids: [BOB],
      updatedAt: pastDate(500),
    })
  );
  await assertFails(bobDb.collection("community_hazards").doc(hazardId).delete());

  // Same user can refresh timestamp without changing count
  await assertSucceeds(
    bobDb.collection("community_hazards").doc(hazardId).update({
      lastReportedAtMs: 1735000200000,
      updatedAt: pastDate(500),
    })
  );
  // Creator can delete
  await assertSucceeds(aliceDb.collection("community_hazards").doc(hazardId).delete());
});

