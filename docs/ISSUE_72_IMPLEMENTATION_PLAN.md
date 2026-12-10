# Kế hoạch triển khai issue #72

Ngày lập 10/12/2026. Nguồn yêu cầu là [issue #72](https://github.com/kikimeomeo/social-ai-agent-nhom4/issues/72), đang mở và assign cho `ZanHopUS`.

## Trạng thái Git và phạm vi

- Đã fetch origin và cập nhật local main bằng fast-forward. Main và origin/main cùng ở `6daab402b419ebbd415f4c6f2ee127c238846cf7` tại thời điểm khảo sát.
- Nhánh làm việc là `feature/72-weekly-insights-budget-failover`, tạo trực tiếp từ main theo quy ước `feature/<issue_id>-<tên-task>`.
- Công việc redesign trước đó được bảo toàn trên nhánh `refactor/socialai-ui-ux-redesign` cùng stash `2b0c343292356a04479406da9f9b2dd2b36514a1`, mô tả `checkpoint: preserve UI redesign before issue 72`. Stash bao gồm thay đổi tracked và file untracked được Git quản lý. File ignored có thể vẫn nằm trên ổ đĩa.
- Không apply stash redesign sang nhánh #72. UI đích của issue này là UI main hiện tại.
- Lượt này chuẩn bị nhánh và kế hoạch. Chưa sửa source, chưa chạy build/test cho tính năng #72.

## Phụ thuộc cần xử lý khi triển khai

Issue yêu cầu rebase sau khi PR của issue #69 merge trước khi nối hai helper vào `AIAgentOrchestrator`. Sau fetch, nhánh remote `fix/69-ux-navigation-f2-f3` ở `ab517bb`, main vẫn ở `6daab40`. Cần kiểm tra trạng thái PR tại thời điểm triển khai, rebase lên main đã chứa thay đổi đó rồi mới sửa điểm gọi LLM. Các sửa Settings, usage, biểu đồ và helper độc lập có thể thực hiện trước.

Đặt chuỗi mới ở cuối `values/strings.xml` và `values-en/strings.xml`, dưới comment `<!-- F7/F8 -->`. Giới hạn sửa DatabaseHelper ở `getRecentUsage()` đúng phạm vi sở hữu issue. Dùng các truy vấn analytics/usage đang có cho tính năng mới.

## Các phát hiện từ source main

| Hiện trạng | Quyết định triển khai |
|---|---|
| `getRecentUsage()` chỉ đọc `reported_cost`; `LlmUsageEvent` chưa có trường estimated cost | Đọc thêm cột có sẵn, thêm trường nullable vào DTO và hiển thị nguồn phí tương ứng |
| `getUsageSummary()` đã dùng reported cost nếu có, nếu thiếu mới dùng estimated cost của cùng request | Tái sử dụng tổng này cho budget. Không cộng hai nguồn phí của cùng request |
| `getConfig()` có thể ép Demo nếu cấu hình chưa xác minh hoặc catalog chưa kiểm tra | UI phản ánh chế độ hiệu lực sau load/lưu/quay lại tab. Không hiển thị tắt Demo trong khi request vẫn đi nhánh Demo |
| Pipeline có nhiều tác vụ song song; có đường gọi thường và SSE | Budget/failover đặt tại ranh giới chung của request, bao phủ từng HTTP attempt mà tránh bọc lặp ở các overload |
| `callLlmApiWithMeta()` và `callLlmApiStreaming()` là private trong orchestrator | Weekly insights cần entry point nhỏ dùng lại đường gọi và usage interceptor hiện có |
| Có `AnalyticsData` và các truy vấn snapshot/metrics, chưa thấy class `AnalyticsSummary` trong source khảo sát | Tổng hợp input có cấu trúc từ các API đang có, không thêm query hoặc schema chỉ để khớp tên trong issue |
| HeroSparkline chuẩn hóa ngày thiếu thành mức sàn và dữ liệu zero thành giá trị dương | Giữ missing thành khoảng trống, zero thành baseline thực |

## Giai đoạn 1 — UX Settings, Recent Usage, dữ liệu và KeyStore

### Demo và token đang sửa

1. Sau mỗi lần load/quay lại Settings, đồng bộ switch với trạng thái Demo hiệu lực trong prefs. Khi tắt với cấu hình đã kiểm tra, lưu chế độ thật. Với cấu hình chưa đủ điều kiện, giữ switch phản ánh Demo và hiện hướng dẫn kiểm tra/lưu key.
2. Sau bật/tắt Demo hoặc lưu cấu hình thành công, refresh thẻ tài khoản ngay trên main thread, có kiểm tra view lifecycle.
3. Theo dõi giá trị token lần cuối đã nạp và trạng thái người dùng chỉnh sửa riêng cho Facebook/Threads. Chỉ nạp prefs nếu ô chưa sửa hoặc giá trị credential đã thay đổi thực sự. Khi kết nối thành công hoặc ngắt kết nối, cập nhật lại mốc giá trị. Không ghi bản token đang nhập vào Bundle/log.
4. Xét riêng token tồn tại, hết hạn, credential Page độc lập và trạng thái tài khoản DB. Trạng thái thiếu credential/hết hạn có thông báo đúng màu, không dùng token OAuth hết hạn để kết luận token Page riêng đã hết hạn.
5. Reset counter có confirm. Hủy không ghi prefs. Xác nhận reset đúng counter cũ, giữ usage ledger nếu thao tác hiện tại chỉ tác động legacy stats.

### Recent Usage và UI thread

1. `DatabaseHelper.getRecentUsage()` thêm `estimated_cost` vào SELECT và mapping nullable. Thêm `estimatedCost` trong `LlmUsageEvent` để biểu diễn dữ liệu đọc được.
2. Settings ưu tiên `reportedCost`, sau đó `estimatedCost`, sau đó Unknown. Phí reported `$0` vẫn là reported. Giữ độ chính xác BigDecimal, nhãn nguồn và đơn vị USD.
3. Chạy truy vấn ngày/tháng/tổng/recent trong executor, chụp chung một mốc thời gian. Trả snapshot kết quả về main với request version và binding của đúng view. Request cũ hoặc callback sau destroy không cập nhật view mới. Gộp refresh liên tiếp khi thích hợp.

### Dữ liệu F7 và mã hóa

1. Dừng seed account/follower giả mới trong repository. Giữ bản ghi DB cũ, không xóa bằng tên hoặc giá trị follower vì thiếu provenance.
2. Kéo refresh analytics thủ công phải kết thúc spinner và báo đúng khi offline, chưa kết nối hoặc đồng bộ lỗi. Chuyển tab tự động không spam Toast.
3. HeroSparkline dùng cờ known khi chuẩn hóa và vẽ, ngắt path qua ngày thiếu. Dữ liệu trống có empty state, zero nằm ở baseline, một điểm vẫn thể hiện được.
4. Đồng bộ hóa `getOrCreateSecretKey()`. Xử lý `IllegalStateException` cùng các lỗi KeyStore theo cơ chế lỗi hiện có. Không ghi plaintext hoặc thay/xóa khóa cũ để che lỗi. Lỗi mã hóa phải ngăn ghi đè credential hợp lệ, giải mã lỗi có trạng thái an toàn để kết nối lại.

Điều kiện chuyển giai đoạn là test Demo, token dirty, expired, reset cancel, phí reported/estimated/zero/unknown, callback muộn và dữ liệu biểu đồ đạt.

## Giai đoạn 2 — Hạn mức ngân sách

### Cấu hình và cách tính

- Hai ô `Token/ngày` và `Chi phí/tháng (USD)`, trống hoặc 0 là không giới hạn. Từ chối giá trị âm, chữ và số vượt miền hỗ trợ. Lưu token bằng long, USD bằng chuỗi thập phân để giữ độ chính xác.
- Bổ sung accessor nhỏ trong `SecurePreferenceManager` vì issue yêu cầu lưu hạn mức tại đây. Không thay định dạng key/token cũ.
- Ngày/tháng theo múi giờ thiết bị, dùng mốc đầu kỳ đến hiện tại, không lấy 24 giờ cố định thay cho ngày lịch.
- Token từ ledger của mọi provider. Phí tháng bằng tổng reported và phần estimated thay thế reported đang thiếu, dùng đúng `getUsageSummary()`.
- Nếu một hạn mức đạt 100%, chặn gọi LLM mới. Nếu chưa chạm trần nhưng một hạn mức đạt 80%, hiển thị cảnh báo. Mức không giới hạn không tạo cảnh báo.
- Khi token/phí không được provider ghi nhận, trình bày phần chưa xác định. Không chuyển Unknown thành miễn phí và không khẳng định ngân sách đã được tính đầy đủ.

### LlmBudgetManager

Tách phần tính ngưỡng thuần Java khỏi truy cập prefs/SQLite để unit test được. Trả trạng thái allowed/warning/blocked cùng hạn mức bị tác động. Dùng BigDecimal cho tỷ lệ USD và so sánh biên chính xác.

Kiểm tra trước mỗi attempt LLM, kể cả retry/failover và weekly report. Thực hiện admission theo một cơ chế dùng chung giữa các tác vụ song song, tính cả request đang chạy khi có thể ước lượng. Ghi rõ một request đã được chấp nhận có thể làm tổng usage thực vượt trần vì chưa biết token/phí cuối cùng. Request đang chạy được ghi usage theo kết quả, request tiếp theo bị chặn khi ledger đạt ngưỡng. Không tuyên bố đây là cơ chế khóa billing từ phía provider.

UI hiển thị cảnh báo 80% có giới hạn lặp, chặn 100% có nút mở Settings và lựa chọn Demo theo thao tác người dùng. Worker trả lỗi budget có cấu trúc, không tự mở Activity/dialog từ nền. Khi chặn trong tạo bài, giữ nội dung đã xong và cho phép tiếp tục sau điều chỉnh cấu hình.

## Giai đoạn 3 — Failover nhà cung cấp

1. `LlmFailoverHelper` chọn provider khác theo thứ tự xác định trong ba provider đã hỗ trợ, dùng cấu hình đã lưu, còn xác minh và catalog/model phù hợp tác vụ.
2. Chỉ failover khi HTTP 429 hoặc 5xx. 400/401/403, nội dung không hợp lệ, cancel hoặc budget blocked dừng theo lỗi tương ứng. Lỗi mạng không có HTTP status giữ logic retry hiện hành.
3. Giữ nguyên fallback model cùng provider, có giới hạn attempt. Sau khi chuỗi đó hết điều kiện retry mới chuyển provider, mỗi provider tối đa một lượt trong cùng request để tránh vòng lặp.
4. Chọn model của đúng tác vụ ở provider phụ, không truyền tên model Gemini sang Groq/OpenRouter. Nếu weekly report dùng model viết bài thì giữ mapping đó khi failover.
5. Cấu hình dự phòng chỉ áp dụng cho lần gọi đang lỗi. Không ghi đè provider/model người dùng đã chọn trong Settings.
6. Với SSE, failover tự động khi lỗi trước khi phát nội dung. Nếu đã phát một phần rồi lỗi, giữ trạng thái partial và cho retry rõ ràng, tránh ghép hai bài hoặc âm thầm nhân đôi phần đã stream.
7. Ghi AgentLog có nguồn/đích/status/thời gian và model thực. Mỗi HTTP attempt đi qua usage interceptor để ghi ledger một lần. Không đưa API key vào log và không cộng thêm token ảo cho bản ghi chuyển provider.
8. Không có provider phụ hợp lệ thì trả lỗi có hướng dẫn cấu hình. Đường fallback Demo hiện có cần ghi rõ nguồn, không báo thành công từ provider phụ khi chưa gọi được.

Nối hai ranh giới request thường/SSE sau khi main đã chứa thay đổi issue #69. Chỉ rebase các commit #72, xử lý conflict theo thay đổi của upstream, không đưa stash redesign vào lịch sử nhánh này.

## Giai đoạn 4 — AI Weekly Insights

1. `WeeklyInsightsGenerator` đọc snapshot SQLite thật trong background, tạo input có khoảng thời gian, kênh có dữ liệu, tương tác, hai mốc follower nếu có và top bài thật. Không cộng snapshot lũy kế thành lượt tăng mới.
2. Trường thiếu vẫn là thiếu. Chưa đủ hai mốc không báo phần trăm tăng trưởng. Không kết luận nguyên nhân tăng/giảm khi không có bằng chứng.
3. Output ngắn gồm tóm tắt tuần và đúng ba hành động tuần tới. Prompt yêu cầu chỉ dựa input và theo ngôn ngữ VI/EN đang chọn. Giới hạn output để dễ đọc và hạn chế token.
4. Online với cấu hình hợp lệ gọi LLM qua đường chung có budget/failover/usage. Demo hoặc offline tổng hợp có cấu trúc tại máy, gắn nhãn nguồn và lưu thời điểm cập nhật.
5. Cache bền qua khởi động lại bằng prefs riêng hoặc file app-private. Key gồm ngày lịch, locale, mode và cấu hình provider/model. Lưu fingerprint dữ liệu đầu vào để nhận biết báo cáo đã cũ. Quay lại tab dùng cache, chỉ tải dữ liệu mới rồi cho người dùng bấm phân tích lại khi cache đã cũ.
6. Gộp các yêu cầu đang chạy cùng key. Cache Demo/offline không được ngăn người dùng phân tích lại bằng LLM khi online. Nút phân tích lại có loading/disable khi chạy, giữ báo cáo cũ nếu lỗi.
7. Hiện `tvWeeklySummary` và nút Phân tích lại bằng AI, kèm nguồn và thời điểm. Khi budget chặn, thông báo đúng và giữ báo cáo/cache hiện có. Callback chỉ cập nhật đúng view/request sau rotation hoặc đổi locale.

## Thứ tự commit dự kiến

| Thứ tự | Nhóm thay đổi | Tên commit gợi ý |
|---|---|---|
| 1 | Demo, token dirty/expired, reset và background usage | `fix(settings): preserve token drafts and align active state #72` |
| 2 | Recent Usage estimated cost, seed, sparkline, KeyStore | `fix(analytics): correct usage sources and missing measurements #72` |
| 3 | Helper budget và cấu hình | `feat(budget): add daily token and monthly cost limits #72` |
| 4 | Helper failover độc lập | `feat(llm): select verified fallback providers #72` |
| 5 | Rebase sau #69, nối budget/failover thường và stream | `feat(agent): enforce budgets and provider failover #72` |
| 6 | Weekly report, cache và UI | `feat(analytics): generate cached weekly insights #72` |
| 7 | Regression, ảnh nghiệm thu và cập nhật tài liệu issue | `test(f7-f8): verify budgets failover and weekly reports #72` |

## Ma trận nghiệm thu

| Nhóm | Các ca bắt buộc |
|---|---|
| Settings | Toggle Demo rồi rời/quay lại; save thành công refresh account; token đang dán giữ qua chuyển tab; chỉ token đã thay đổi mới nạp lại; expired FB/Threads; Page token riêng; reset hủy/xác nhận |
| Usage | reported 0; estimated 0; estimated >0 khi thiếu reported; cả hai có thì chọn reported; cả hai null; chi phí rất nhỏ; ledger trước thay đổi; query lỗi và callback muộn |
| Budget | <80%, đúng 80%, dưới 100%, đúng 100%, >100% cho token và USD; giới hạn 0; hai giới hạn khác trạng thái; rollover ngày/tháng; unknown usage; gọi song song; block không tạo HTTP attempt |
| Failover | 429, 500, 503 chuyển đúng provider/model; không chuyển 400/401/403; bỏ provider chưa xác minh/key trống/model sai; hết danh sách; cancel; budget blocked; model fallback cùng provider; SSE partial không ghép output |
| Weekly | SQLite đủ/thiếu/một kênh/zero; không có hai mốc; Demo/offline/online; output ba hành động; cache hit khi đổi tab; phân tích lại; đổi ngày/locale; lỗi giữ báo cáo cũ; nhiều click chỉ một request |
| KeyStore và biểu đồ | Tạo key đồng thời; KeyStore lỗi không ghi plaintext/ghi đè key; ngày thiếu là khoảng trống; zero, một điểm, empty |
| Regression | F789StorageTest, F789AcceptanceTest, ApiSettingsUiTest, GeminiFreeFallbackTest, ParallelVisualGenerationTest, usage interceptor/pricing và các test domain hiện có |

Unit test riêng cho budget và failover là yêu cầu của issue. Dùng fake clock, dữ liệu ledger và fake HTTP để kết quả lặp lại được. Không dùng key thật hoặc gửi bài/bình luận thật trong regression.

Chạy `testDebugUnitTest`, `assembleDebug`, `assembleDebugAndroidTest`, `lintDebug` và instrumentation phù hợp. Windows hiện có đường dẫn tiếng Việt nên cần xác minh Gradle runner ngay ở baseline. Nếu runner gặp ClassNotFoundException, sửa cấu hình chạy bằng đường dẫn/classpath phù hợp và ghi lệnh tái hiện. JUnit trực tiếp có thể dùng để chẩn đoán, nhưng chưa coi là đã đạt điều kiện riêng `testDebugUnitTest` của issue.

Ảnh nghiệm thu chỉ chọn các màn liên quan trực tiếp — Settings cấu hình budget/cảnh báo, Recent Usage ba nguồn phí, weekly report thật/local/cache/lỗi. Không bàn giao APK theo yêu cầu hiện tại của người dùng.

## Điều kiện hoàn thành và PR

- Tất cả checklist issue có source và test tương ứng, hai helper đã nối qua các entry point thường/SSE, weekly report có nguồn dữ liệu và cache rõ ràng.
- Xác minh hạn mức trước request, failover đúng tác vụ, phí/tokens ghi một lần cho mỗi attempt và không lộ credential.
- Có kết quả build/test thực, ghi riêng giới hạn môi trường và các ca live chưa chạy.
- PR theo template, liên kết `Closes #72`, yêu cầu hai reviewer/approve theo hợp đồng. Push/PR thực hiện khi được người dùng yêu cầu ở bước đó.
