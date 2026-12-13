# AlertGrid - Campus Deadline Radar & Automated Alert Engine

**Track:** Track 2 — Notice Radar (*Stop deadlines getting buried*)  
**Event:** AWS CodeQuest — KIIT University (13 December 2026)  
**Live App URL:** `<your-aws-amplify-url>`  
**Demo Videos:** [Project Demo Video](#) | [AWS Architecture & Console Walkthrough](#)

---

## 1. Problem & Solution

### The Problem
College students miss critical exam registration deadlines, scholarship windows, society recruitments, and sudden room/schedule changes because official circulars get buried across noisy WhatsApp groups, emails, and campus portals.

### How AlertGrid Solves It
**AlertGrid** turns unstructured campus circulars and screenshots into a verified, urgency-ranked live radar:
1. **Multi-Modal Capture (Image + Text):** Students or Class Representatives (CRs) paste a WhatsApp message or upload a notice poster/screenshot.
2. **Automated OCR & AI Structuring:** **Amazon Rekognition** extracts text from screenshots, and **Amazon Bedrock (Nova Micro)** parses the deadline, venue/room, category, target student groups, and required action item.
3. **Human-in-the-Loop Approval Gate:** Because dates in screenshots can be ambiguous, AlertGrid presents a **Verify & Approve** review screen so an organizer confirms or edits the extracted fields before alerts go live.
4. **Personalized Cohort Radar Feed:** Students filter their radar by the exact classes, clubs, and hostels they belong to (`CSE-AIML-1st-Yr`, `AWS-Builder-Group`, `Scholarship-Cell`, `Hostel-KP7`), ranked automatically by time remaining.
5. **Change Diff Alerts & Read Receipts:** When a room or deadline moves (e.g., `Room C-211 -> C-212`), organizers issue a one-click Change Alert showing the exact before/after diff and tracking **"Who Has Seen It"** in real time.
6. **Automated Pre-Deadline Reminders:** **Amazon EventBridge Scheduler** and **Amazon SNS** trigger timely email/push reminders before deadlines expire.

---

## 2. System Architecture

```text
+-----------------------+       +-----------------------+       +-----------------------+
|  Student / Organizer  | ----> |     AWS Amplify       | ----> |    Amazon Cognito     |
|   (Web / Mobile UI)   |       |  (HTTPS Web Hosting)  |       | (Student & CR Auth)   |
+-----------------------+       +-----------------------+       +-----------------------+
                                            |
                                            v
                                +-----------------------+
                                |  Amazon API Gateway   |
                                |     (HTTP API)        |
                                +-----------------------+
                                            |
                                            v
                                +-----------------------+
                                |      AWS Lambda       |
                                | (Python 3.12 Backend) |
                                +-----------------------+
                                  /      |      |      \
                                 v       v      v       v
                   +--------------+ +--------+ +----------+ +------------------+
                   |  Amazon S3   | |Amazon  | |Amazon    | | Amazon DynamoDB  |
                   | (Notice Img) | |Rekog.  | |Bedrock   | | (Notice Ledger & |
                   +--------------+ |(OCR)   | |(Nova NLP)| |  Read Receipts)  |
                                    +--------+ +----------+ +------------------+
                                                                      |
                                                                      v
                                                            +------------------+
                                                            |   EventBridge    |
                                                            | Scheduler + SNS  |
                                                            | (Deadline Alerts)|
                                                            +------------------+
```

---

## 3. AWS Services Used (8 Active Services — 100% Free-Tier Safe)

| AWS Service | Role in AlertGrid |
| :--- | :--- |
| **AWS Amplify** | Continuous GitHub CI/CD deployment and global HTTPS hosting for the AlertGrid frontend. |
| **Amazon Cognito** | User Pool authentication separating Student viewers and CR/Organizer publishers. |
| **Amazon API Gateway** | Exposes CORS-enabled RESTful HTTP endpoints (`/notices`, `/extract`, `/notices/change`, `/notices/seen`). |
| **AWS Lambda** | Serverless Python (`boto3`) backend orchestrating image uploads, OCR, AI extraction, change logs, and reminder triggers. |
| **Amazon S3** | Durable object storage for uploaded notice flyers, circulars, and WhatsApp screenshots. |
| **Amazon Rekognition** | Optical Character Recognition (`DetectText`) extracting text from uploaded notice screenshots without paid-tier restrictions. |
| **Amazon Bedrock** | Foundation model inference (`amazon.nova-micro-v1:0`) converting raw notice text into structured deadlines, venues, and target cohorts. |
| **Amazon DynamoDB** | Low-latency NoSQL ledger storing verified notices, urgency metadata, change diff history, and live read receipts. |
| **Amazon EventBridge Scheduler & SNS** | Schedules automated pre-deadline reminders and dispatches instant email notifications on new or updated notices. |

> **Cost & Guardrail Compliance:** Built strictly with serverless, pay-per-request, Free-Tier-eligible services. Zero usage of Amazon Aurora, NAT Gateways, OpenSearch, EKS, or restricted services like Textract.

---

## 4. Repository Structure

```text
alert-grid/
├── frontend/
│   └── index.html             # Single-page Radar UI, OCR uploader, Human Approval Gate & Change Diffs
├── backend/
│   └── lambda_function.py     # Unified AWS Lambda handler (S3, Rekognition, Bedrock, DynamoDB, Scheduler, SNS)
├── .gitignore                 # Excludes .env, credentials, local caches, and build artifacts
└── README.md                  # Architecture diagram, setup steps, and disclosures
```

---

## 5. Setup & Deployment Instructions

### Prerequisites
- An AWS Account (recommended region: `us-east-1` for Bedrock Nova Micro, Rekognition, and EventBridge Scheduler)
- GitHub account connected to **AWS Amplify**

### Step 1: Clone the Repository
```bash
git clone https://github.com/pratikmishra443/AlertGrid
cd AlertGrid
```

### Step 2: Provision Core AWS Resources
1. **Amazon DynamoDB:**
   - Create table `AlertGridNotices` with Partition Key `noticeId` (`String`).
2. **Amazon S3:**
   - Create bucket `alert-grid-notices-<unique-id>` to store uploaded notice screenshots.
3. **Amazon SNS:**
   - Create Standard topic `AlertGridAlerts`, copy its **Topic ARN**, and subscribe your notification email(s).
4. **Amazon Cognito:**
   - Create a User Pool with **Email** sign-in and an App Client (SPA / public client without secret). Copy the **User Pool ID** and **App Client ID**.

### Step 3: Configure IAM Role & Deploy AWS Lambda
1. Create IAM Role `AlertGridLambdaRole` trusted by `lambda.amazonaws.com` and `scheduler.amazonaws.com` with permissions for `dynamodb:*`, `s3:PutObject`, `s3:GetObject`, `rekognition:DetectText`, `bedrock:InvokeModel`, `sns:Publish`, `scheduler:CreateSchedule`, `iam:PassRole`, and `lambda:InvokeFunction`.
2. Create Lambda function `AlertGridAPI` (**Python 3.12**, **30s timeout**) using `backend/lambda_function.py`.
3. Set Lambda **Environment Variables**:
   - `TABLE_NAME` = `AlertGridNotices`
   - `BUCKET_NAME` = `<your-s3-bucket-name>`
   - `SNS_TOPIC_ARN` = `<your-sns-topic-arn>`
   - `SCHEDULER_ROLE_ARN` = `<your-AlertGridLambdaRole-arn>`

### Step 4: Expose API Gateway
1. Create an **HTTP API** in Amazon API Gateway integrated with `AlertGridAPI`.
2. Add route `ANY /{proxy+}` on the `$default` stage and enable CORS (`*` origin, `GET, POST, PUT, OPTIONS` methods).
3. Copy the **API Gateway Invoke URL**.

### Step 5: Deploy Frontend on AWS Amplify
1. Paste your **API Gateway Invoke URL** and **Cognito IDs** into the configuration block at the top of `frontend/index.html`.
2. Push changes to GitHub and deploy the `frontend/` directory via **AWS Amplify Hosting**.

---

## 6. Security & Hygiene
- **Zero Hardcoded Secrets:** No AWS Access Keys, Secret Keys, Account IDs, or `.env` files exist anywhere in this repository or its commit history.
- **Least-Privilege Execution:** All AWS service-to-service calls authenticate exclusively via IAM Execution Roles.

---

## 7. AI Tools & Open-Source Libraries Disclosure
- **AI Assistance:** Google Gemini was used during the hackathon for AWS service architecture planning, code scaffolding, and documentation drafting.
- **Managed AI Models:** Amazon Bedrock (`amazon.nova-micro-v1:0`) and Amazon Rekognition (`DetectText`) are used at runtime for notice parsing and OCR.
- **Open-Source Libraries:** Tailwind CSS, Lucide Icons, and AWS SDK for Python (`boto3`).
