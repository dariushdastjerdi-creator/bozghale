# راه‌اندازی واقعی سرور OpenJarvis برای بزغاله

این راهنما اتصال واقعی را فعال می‌کند؛ صرف نصب APK، سرور OpenJarvis را اجرا نمی‌کند.

## سریع‌ترین مسیر میزبانی

مخزن رسمی OpenJarvis یک Render Blueprint آماده دارد:

https://dashboard.render.com/blueprint/new?repo=https://github.com/open-jarvis/OpenJarvis

1. با حساب GitHub وارد Render شو و Blueprint رسمی را باز کن.
2. در صورت درخواست، کلید API ارائه‌دهنده مدل (در Blueprint رسمی، `OPENAI_API_KEY`) را فقط در Render وارد کن؛ آن را در چت یا مخزن GitHub قرار نده.
3. Blueprint را ایجاد کن و منتظر بمان تا health check مسیر `/health` موفق شود.
4. از داشبورد Render، دامنه سرویس و مقدار تولیدشده `OPENJARVIS_API_KEY` را بردار.
5. در بزغاله، بخش ابزارها و سپس «تنظیم اتصال OpenJarvis» را باز کن. دامنه HTTPS و کلید سرور را وارد و ذخیره کن.
6. در گفت‌وگو با بزغاله از او بخواه سلامت OpenJarvis را بررسی کند و مدل‌ها، عامل‌ها و مهارت‌های نصب‌شده را فهرست کند.

## محدودیت مهم پلن رایگان Render

فایل‌سیستم سرویس رایگان Render موقتی است و سرویس پس از بی‌کاری خاموش می‌شود؛ پایگاه داده محلی، توکن‌های کانکتورها و حافظه OpenJarvis ممکن است با restart یا deploy از بین بروند. برای دستیار دائمی با حافظه پایدار، دیسک پایدار/سرویس پولی یا datastore خارجی لازم است. بنابراین پلن رایگان فقط برای آزمایش اتصال است، نه استفاده دائمی.

## امکاناتی که بزغاله از API رسمی فراخوانی می‌کند

- `GET /health`، `GET /v1/models`، `POST /v1/chat/completions`
- `GET /v1/agents`، `POST /v1/agents`، `POST /v1/agents/{agent_id}/message`
- `GET /v1/channels` و `GET /v1/channels/status`، `POST /v1/channels/send`
- `POST /v1/memory/search` و `POST /v1/memory/store`
- `GET /v1/skills` و `GET /v1/sessions`

ایجاد عامل، واگذاری کار به عامل راه دور، نوشتن حافظه و ارسال پیام در بزغاله نیازمند تأیید کاربر است. مهارت‌ها و کانال‌ها باید ابتدا در خود OpenJarvis نصب و پیکربندی شوند. نصب مهارت از API در upstream فعلاً پیاده‌سازی نشده است.

مستندات رسمی:
- https://open-jarvis.github.io/OpenJarvis/deployment/render/
- https://open-jarvis.github.io/OpenJarvis/deployment/api-server/
