# The sample persists only these public DTOs with Gson, never VerifiedAuditProof or secret material.
-keep class io.clairveil.reservation.NoteReservationRecord { *; }
-keep class io.clairveil.reservation.NoteReservationStatus { *; }
-keep class io.clairveil.core.scan.PrivacyScan** { *; }
-keep class io.clairveil.core.types.Bytes32 { *; }
-keep class io.clairveil.sample.data.SampleCheckpoint { *; }
