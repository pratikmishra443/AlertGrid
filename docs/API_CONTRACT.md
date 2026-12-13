# AlertGrid REST API contract

Base URL: the API Gateway HTTP API invoke URL. All successful and error responses are JSON and include:

```http
Access-Control-Allow-Origin: *
Access-Control-Allow-Headers: Content-Type,Authorization
Access-Control-Allow-Methods: GET,POST,PUT,OPTIONS
```

The Lambda proxy response has `isBase64Encoded: false`. Paths are normalized for trailing slashes.

## `GET /notices`

Returns verified notices ordered by ascending deadline. Optional `cohort` matches a target group case-insensitively; notices targeting `All-Students` are included for every cohort.

```http
GET /notices?cohort=CSE
```

**200**

```json
{
  "notices": [
    {
      "noticeId": "NTC-A1B2C3",
      "title": "Project submission",
      "deadline": "2027-01-20T15:30:00+05:30",
      "venue": "Lab 4",
      "category": "Academic",
      "targetGroups": ["CSE"],
      "actionItem": "Submit the project",
      "confidence": 0.9,
      "studentName": "Organizer",
      "verified": true,
      "seenBy": [],
      "changeLog": [],
      "imageUrl": null
    }
  ]
}
```

**400** is not used for a missing/unknown cohort; that simply returns an empty list. **500** indicates an internal service failure.

## `POST /extract`

Creates an unapproved extraction draft. Supply at least one of `text` or `imageBase64`. Image values may be a base64-encoded PNG/JPEG/WebP data URL or raw base64 image bytes. Decoded images are limited to 5 MiB. Image files are written to the private S3 `notices/` prefix before Rekognition OCR.

```json
{
  "text": "CSE project presentation. Deadline: 2027-01-20 15:30. Venue: Lab 4",
  "imageBase64": null
}
```

**200**

```json
{
  "draft": {
    "title": "CSE project presentation.",
    "deadline": "2027-01-20T15:30+05:30",
    "venue": "Lab 4",
    "category": "Academic",
    "targetGroups": ["CSE"],
    "actionItem": "Review the notice and confirm required action",
    "confidence": 0.35,
    "verified": false,
    "seenBy": [],
    "changeLog": []
  }
}
```

The organizer must review and approve the extracted values before calling `POST /notices`. Missing or malformed model dates are replaced with a deadline 18 hours from the current time in India Standard Time. **400** covers missing text and image, malformed base64, unsupported image MIME, and images over 5 MiB. **500** covers storage/OCR failures not handled by the model fallback.

## `POST /notices`

Broadcasts a human-approved notice. `title` and `studentName` are required and non-blank. `deadline` is an ISO-8601 date-time; omitted values default to 18 hours from now in IST. `noticeId`, `verified`, `seenBy`, and `changeLog` are assigned by the service.

```json
{
  "title": "CSE project presentation",
  "deadline": "2027-01-20T15:30:00+05:30",
  "venue": "Lab 4",
  "category": "Academic",
  "targetGroups": ["CSE"],
  "actionItem": "Bring your project report",
  "confidence": 0.9,
  "studentName": "Organizer"
}
```

**201**

```json
{
  "notice": {
    "noticeId": "NTC-A1B2C3",
    "title": "CSE project presentation",
    "deadline": "2027-01-20T15:30+05:30",
    "venue": "Lab 4",
    "category": "Academic",
    "targetGroups": ["CSE"],
    "actionItem": "Bring your project report",
    "confidence": 0.9,
    "studentName": "Organizer",
    "verified": true,
    "seenBy": [],
    "changeLog": []
  }
}
```

Successful broadcasts publish an SNS alert and schedule a one-time Lambda reminder for the earlier of one hour before the deadline or at least two minutes from now. **400** indicates invalid/missing required input or an invalid date. **500** indicates a DynamoDB, SNS, or Scheduler failure.

## `POST /notices/change`

Changes a verified notice's deadline and/or venue. `noticeId`, `updatedBy`, and at least one of `newDeadline` or `newVenue` are required. A non-blank `reason` is recommended; the service supplies a default when omitted. `seenBy` is reset to the updater.

```json
{
  "noticeId": "NTC-A1B2C3",
  "newDeadline": "2027-01-21T11:00:00+05:30",
  "newVenue": "Auditorium",
  "reason": "Room booking changed",
  "updatedBy": "Organizer"
}
```

**200**

```json
{
  "notice": {
    "noticeId": "NTC-A1B2C3",
    "title": "CSE project presentation",
    "deadline": "2027-01-21T11:00+05:30",
    "venue": "Auditorium",
    "targetGroups": ["CSE"],
    "verified": true,
    "seenBy": ["Organizer"],
    "changeLog": [
      {
        "changedAt": "2027-01-19T13:00+05:30",
        "reason": "Room booking changed",
        "updatedBy": "Organizer",
        "changes": {
          "deadline": {
            "previous": "2027-01-20T15:30+05:30",
            "updated": "2027-01-21T11:00+05:30"
          },
          "venue": {
            "previous": "Lab 4",
            "updated": "Auditorium"
          }
        }
      }
    ]
  }
}
```

The change is stored as a structured diff, deadline changes update the reminder, and the SNS alert is prefixed `[URGENT CHANGE]`. **400** covers invalid input/date; **404** means no matching notice; **500** indicates a persistence/notification failure.

## `POST /notices/seen`

Adds a student's read receipt idempotently. `noticeId` and `studentName` must be non-blank.

```json
{
  "noticeId": "NTC-A1B2C3",
  "studentName": "A Student"
}
```

**200**

```json
{
  "noticeId": "NTC-A1B2C3",
  "seenBy": ["A Student"]
}
```

Repeating a student's receipt does not add a duplicate. **400** covers missing/blank values; **404** means no matching notice; **500** indicates a DynamoDB failure.

## `OPTIONS` and error responses

API Gateway handles preflight through its CORS configuration; Lambda also returns **200** with the full CORS headers for an `OPTIONS` request. Every Lambda HTTP response, including **400**, **404**, and **500**, has the CORS headers above.

```json
{ "error": "noticeId must not be blank" }
```

**500** deliberately returns a generic error body; detailed failure context is written to CloudWatch Logs.

## Scheduler invocation

The one-time EventBridge Scheduler target invokes the same Lambda with this event:

```json
{
  "source": "alertgrid.scheduler",
  "noticeId": "NTC-A1B2C3"
}
```

The handler fetches the notice and publishes a `[DEADLINE REMINDER]` SNS message.
