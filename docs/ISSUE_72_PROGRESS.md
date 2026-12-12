# Checkpoint issue #72

Nhánh `feature/72-weekly-insights-budget-failover`, nền main `6daab40`. Người dùng đã cho phép triển khai, tự kiểm thử, sau đó yêu cầu push và mở PR. PR giữ draft vì phần tích hợp orchestrator còn phụ thuộc #69.

## Đã triển khai

- Recent Usage đọc estimated_cost có sẵn trong SQLite, DTO và UI phân biệt reported/estimated/unknown, reported zero được ưu tiên.
- Settings query usage ở executor, có request version/binding để bỏ callback cũ. Token đang sửa giữ qua đổi tab, kể cả khi xóa ô nhập về trống.
- Đồng bộ switch Demo hiệu lực khi load lại; tắt chỉ kích hoạt cấu hình đã xác minh. Cập nhật thẻ tài khoản sau đổi mode/lưu AI.
- Cảnh báo hết hạn Facebook/Threads được xét trước trạng thái connected, tách Page credential riêng khỏi token OAuth.
- Reset legacy counter có confirm, giữ ledger.
- Dừng seed mới account/follower giả, giữ DB cũ. Sparkline tách missing/zero. KeyStore tạo key có synchronized và trả lỗi an toàn.
- LlmBudgetManager tính biên 80%/100% bằng BigDecimal, có hai cấu hình token/ngày và USD/tháng, UI validate và lưu prefs.
- LlmFailoverHelper chọn provider đã xác minh khác provider chính, giới hạn 429/5xx và loại provider đã thử.
- WeeklyInsightsGenerator tổng hợp số liệu thật, Demo/offline có báo cáo local với ba hành động. Online gọi API qua client ghi usage, kiểm tra budget/failover và log.
- Cache báo cáo theo ngày/locale/mode/provider/model, lưu dấu dữ liệu để báo cũ khi measurements đổi, giữ báo cáo trước khi refresh lỗi.
- UI báo cáo có nguồn, thời gian, nút phân tích lại, xử lý budget blocked và mở Settings.

## Kiểm thử

- Lần build đầu phát hiện tên API repository khác kế hoạch, đã sửa dùng getAnalyticsData() đúng entry point.
- Gradle unit runner lỗi ClassNotFoundException khi đường dẫn có tiếng Việt. Đã chạy thành công testDebugUnitTest và build qua ổ Q tạm trỏ cùng workspace. Script gỡ ổ trong finally.
- Đã thêm test biên budget, provider selection và local report, sau đó thêm test fake HTTP/status/response parsing, estimated cost storage và Settings dirty-token/budget validation.
- Gradle `testDebugUnitTest`: **104/104 passed**, 0 failures/errors/skipped (22 XML suites).
- `assembleDebug`, `assembleDebugAndroidTest`, `lintDebug`: **BUILD SUCCESSFUL**. Lint còn 483 warnings, không có Error; không coi warnings là đã xử lý toàn bộ.
- Emulator Pixel_8 / Android: **24/24 instrumentation tests passed**: Issue72SettingsTest, ApiSettingsUiTest, F789AcceptanceTest, F789StorageTest, ApiConfigurationStorageTest.
- Đã sửa thêm kích thước tvWeeklySummary từ 0dp thành match_parent/wrap_content; test kiểm tra có kích thước thật và ba hành động.
- Cache thêm scope tài khoản/kết nối, input online có follower snapshots thật. Callback báo cáo chụp generator của đúng view, không dùng generator view mới.
- `git diff --check` pass. DatabaseHelper chỉ đổi getRecentUsage(), strings mới ở cuối dưới F7/F8.
- Ảnh bằng instrumentation nằm trong `artifacts/issue72/`: issue72-weekly.png, issue72-budget.png, f789-analytics-fixture.png, f789-usage-fixture.png. Dữ liệu fixture được xóa theo ID, locale/network và hạn mức/Demo của test được khôi phục.
- HTTP online được kiểm bằng fake responses (Gemini thought parts, Groq content, 503 và malformed), chưa kiểm chứng bằng key thật hoặc dịch vụ live. Không tuyên bố failover qua dịch vụ thật đã nghiệm thu.
- Đã quan sát ảnh weekly hiển thị nguồn Demo/offline, dữ liệu thiếu rõ ràng, đủ 3 hành động và nút phân tích. Đã cập nhật ảnh budget sau khi bổ sung chờ layout trước chụp; test bổ sung khẳng định control isShown và có kích thước thật. Lượt riêng test này pass 1/1 sau sửa helper chụp ảnh.

## Phụ thuộc còn mở

Main sau fetch cuối lượt vẫn ở 6daab40, chưa chứa ab517bb của issue #69. Theo yêu cầu issue #72, chưa sửa hai điểm gọi thường/SSE trong AIAgentOrchestrator trước khi PR đó merge và rebase.

Vì vậy budget/failover hiện áp dụng cho đường weekly insights mới, chưa áp dụng cho tạo bài, rewrite, hook, bình luận hoặc dịch tìm ảnh của orchestrator. Đây là phần bắt buộc còn thiếu để nghiệm thu toàn bộ issue. Không công bố hoàn thành issue khi còn phần này.

## Git

Chuẩn bị commit/push phần đã kiểm thử và mở draft PR theo yêu cầu tiếp theo của người dùng. Redesign cũ ở stash 2b0c343292356a04479406da9f9b2dd2b36514a1 trên nhánh refactor/socialai-ui-ux-redesign, không apply sang nhánh #72.

## Kết luận nghiệm thu

**Đạt phần độc lập; chưa đạt toàn bộ issue #72.**

Đã hoàn thành Settings/usage/KeyStore/sparkline, generator và UI báo cáo tuần, cấu hình/logic thuần budget và chọn provider dự phòng, áp dụng budget/failover cho request weekly mới.

Sau khi PR của #69 merge: rebase nhánh này lên main mới; nối budget/failover vào đường gọi thường và SSE của orchestrator; kiểm tra đúng model từng tác vụ, cảnh báo 80% khi gọi Agent, chặn 100%, giữ kết quả dở dang, log failover, không retry 401/403/400/network/cancel, mỗi provider thử hữu hạn; kiểm thử pipeline song song và stream trước/sau khi đã nhận chunk. Cần chạy lại unit/build/instrumentation sau tích hợp.

Bước này là phụ thuộc được ghi trực tiếp trong issue, không phải một yêu cầu xin duyệt thêm. Người dùng đã cho phép push và mở PR; giữ draft, chưa merge, không bàn giao APK.

## Tiếp tục ngày 12/12/2026 — review PR74

Đã cập nhật main (vẫn 6daab40) và sửa các mục review độc lập trên nhánh hiện tại. Chi tiết trạng thái từng mục/test tại [PR74_REVIEW_FIXES.md](PR74_REVIEW_FIXES.md). Phần orchestrator tiếp tục chờ PR73/#69 merge theo review. Người dùng đã yêu cầu push và đăng comment kết quả nghiệm thu cho lượt sửa này.
