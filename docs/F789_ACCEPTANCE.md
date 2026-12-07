# Nghiệm thu phần bắt buộc F7 / F8 / F9

Nhánh đích: `feature/67-free-api-web-images` (PR68). Ngày 07/12/2026, người dùng yêu cầu kiểm tra lại, nghiệm thu và push mã nguồn; giữ nguyên nội dung và bình luận PR.

Phạm vi: các yêu cầu bắt buộc [B] trong `ProjectRecord.md:85-110`. Người dùng chấp nhận tìm và tải ảnh web; ô model ảnh điều khiển dịch truy vấn tìm ảnh. Các mục nâng cao [N] như ngân sách, failover provider, báo cáo AI tuần, widget và mục tiêu tăng trưởng không nằm trong đợt này. Demo hiện có được giữ lại.

## F7 — Thống kê tăng trưởng

- Lưu like/comment/share theo bài và kênh, cùng mẫu số follower khi API có trả về. Threads có thêm lượt xem; nếu metric tùy chọn bị từ chối bằng HTTP 400, thử lại chỉ với like/reply. Không lặp truy vấn qua lỗi quota/quyền.
- ER được định nghĩa rõ: **(like + bình luận) / follower gần nhất × 100**. Giao diện hiển thị ER từng bài và theo kênh. Không có số follower hợp lệ hoặc chưa có phép đo tương tác thì hiển thị chưa đủ dữ liệu, không hiển thị 0% giả. Lượt xem là views/impressions, không được gọi là reach duy nhất.
- Snapshot theo ngày không phụ thuộc quyền đọc follower. Đồng bộ thiếu một loại chỉ số không ghi đè chỉ số đã có cùng ngày bằng giá trị unknown.
- Biểu đồ chỉ lấy 7 ngày lịch gần nhất. Ngày không đo được là khoảng trống, không phải 0. Follower và tương tác có lịch sử riêng về mức độ khả dụng.
- Chỉ số tuần là **mức tăng quan sát được từ chênh lệch các snapshot** trong cửa sổ 7 ngày, không cộng toàn bộ số tích lũy. Lần đo đầu là baseline. Đây không phải số event đầy đủ do nền tảng cung cấp theo ngày; UI giải thích cách tính.
- Top bài và so sánh kênh dựa trên các bài đăng qua app đã đồng bộ; không suy rộng thành toàn bộ tài khoản mạng xã hội.
- `AnalyticsSyncWorker` đọc số liệu mỗi 6 giờ, yêu cầu mạng, đăng ký duy nhất, delay đầu 15 phút và retry có giới hạn. Android có thể trì hoãn công việc nền. Worker này không đăng bài/trả lời bình luận.

## F8 — Token và chi phí

- Mỗi lượt HTTP LLM có UUID riêng; schema lưu provider, model yêu cầu/thực tế, thời gian, trạng thái HTTP, token vào/ra/tổng nếu API trả về và phí nếu API báo. Không lưu key, header, prompt hoặc nội dung phản hồi trong ledger.
- Interceptor đọc metadata JSON/SSE. Usage SSE lặp được coi là số tích lũy, không cộng lặp. Đóng/ngắt stream giữ metadata đã nhận. Nếu bị ngắt trước usage thì ghi unknown; không suy số token từ độ dài văn bản.
- Ghi ngay theo lượt gọi, kể cả probe hoặc response bị app từ chối vì JSON không hợp lệ. Hủy pipeline không làm mất usage của các lượt đã nhận. Retry/fallback là các request riêng và ghi đúng model thực tế.
- SQLite INSERT với khóa request duy nhất giữ tổng nguyên tử; không còn cộng đồng thời bằng read/modify/write SharedPreferences. Tổng ngày/tháng dùng mốc lịch/múi giờ của thiết bị.
- Không trộn ba khái niệm: token API báo; phí API báo; ước tính theo giá công bố. Mỗi số tiền kèm số lượt có dữ liệu. Giá không biết giữ unknown. Giá ước tính không xác nhận gói thanh toán và không phải hóa đơn.
- Số cũ được giữ riêng, có nhãn ước tính cũ. Nút xóa số cũ không xóa ledger mới.
- Cài đặt đọc lại usage khi mở thống kê, khi quay lại màn hình và sau probe thành công/thất bại. Có danh sách 8 request gần nhất với model, token vào/ra, tổng và phí API.
- OpenRouter luôn có trần giá 0 và yêu cầu `usage.include=true`; đọc trực tiếp `usage.cost` khi được trả về. Không dùng giá Groq để ước tính request OpenRouter dù model ID giống nhau.

### Giá văn bản chuẩn dùng cho ước tính — đối chiếu 07/12/2026

Đơn vị USD / 1 triệu token vào, ra. Chưa áp dụng free tier, cache, công cụ hoặc hóa đơn/tax. Gemini reasoning được tính trong output khi có tổng token/metadata hỗ trợ.

| Provider | Model | Vào | Ra |
| --- | --- | ---: | ---: |
| Gemini | 3.5 Flash-Lite | 0.30 | 2.50 |
| Gemini | 3.1 Flash-Lite | 0.25 | 1.50 |
| Gemini | Gemma 4 26B A4B / 31B | 0 | 0 |
| Groq | GPT-OSS 20B | 0.17 | 0.36 |
| Groq | GPT-OSS 120B | 0.33 | 0.71 |
| Groq | Qwen 3.8 27B | 0.80 | 4.00 |
| OpenRouter | Router/free routes | Dùng phí API báo | Dùng phí API báo |

Nguồn: [Google pricing](https://aistudio.google.com/docs/pricing), [Groq models](https://console.groq.com/docs/models), [OpenRouter usage accounting](https://openrouter.ai/blog/announcements/smarter-charts-inline-svgs-and-live-usage-accounting/), [Threads insights](https://developers.facebook.com/documentation/threads/insights).

## F9 — VI/EN và offline

- Dùng resource VI/EN cho các nhãn mới, progress/lỗi AI, trạng thái đồng bộ, thông báo kết nối và notification bình luận/cảnh báo an toàn. Không dịch nội dung người dùng hay prompt nghiệp vụ theo ngôn ngữ giao diện.
- Home/Inbox/Analytics đọc SQLite; số liệu/usage xem được khi offline. Offline không chạy nhánh sinh comment Demo như một lần đồng bộ mạng.
- DB v9 → v10 thêm ledger và cột analytics theo hướng cộng thêm. Các cột ảnh thiếu ở bản test cũ vẫn được sửa khi mở DB; giữ bản nháp, ảnh và cấu hình key.

## Nghiệm thu tự động

- Unit: **89/89 đạt**. Có metadata JSON, model thực tế, SSE lặp, đóng sớm, ngắt sau usage, lỗi mạng, probe JSON lỗi vẫn ghi token, giá không biết và ranh giới provider.
- Android hồi quy: **28/28 đạt**. Bao gồm migration/ledger/history/worker, cấu hình/model, bản nháp ảnh, phục hồi review và chọn ảnh.
- Nhóm UI cuối **5/5 đạt** sau sửa bố cục ER và cập nhật usage khi màn hình đã mở. Android Lint: **0 lỗi, 477 cảnh báo**; build debug thành công.
- Ledger concurrency: 80 request chạy 4 thread, insert lặp cùng ID không cộng đôi; tổng 240 token và tổng Decimal đúng.
- Có test ranh giới tháng, unknown khác 0, lịch sử 7 ngày/gap/follower unknown, baseline, upsert một phần, ER có mẫu số và đăng ký worker không trùng.
- Test UI thao tác nút English, tắt Wi-Fi/mobile, hiển thị analytics/usage khác 0 và kiểm tra lỗi AI được dịch. Fixture chỉ tồn tại trong test, xóa theo ID, khôi phục mạng/locale; không xóa dữ liệu người dùng.

## Giới hạn nghiệm thu

Không đăng bài/trả lời thật; không tạo nội dung bằng key thật trong đợt này. Phản hồi LLM dùng fixture. Chưa kiểm chứng mọi quyền/số liệu của tài khoản Facebook/Threads thật hay thời điểm Android thực thi worker trên thiết bị thật. API thiếu chỉ số/usage thì app hiển thị thiếu dữ liệu, không bịa số. Không thể khôi phục số token của request bị ngắt trước khi API trả usage hoặc của các bản app cũ chưa ghi ledger.

## Gợi ý kiểm tra thủ công

1. Cài APK debug, mở Cài đặt → Thống kê sử dụng. Kết nối một model rồi mở thống kê: token/HTTP/model của lượt probe phải xuất hiện ngay; kiểm tra riêng token API báo và ước tính.
2. Tạo bài, chọn model dịch riêng nếu cần; thử hủy giữa chừng. Các request đã có usage vẫn nằm trong nhật ký; request thiếu usage hiện unknown.
3. Mở Analytics, làm mới kênh có quyền đọc số liệu. Kiểm tra like/comment/share, ER và follower; số thiếu phải hiện chưa có dữ liệu. Cần ít nhất hai lần đo để có tăng trưởng quan sát được.
4. Chuyển VI/EN, tắt mạng, xem lại bài nháp/comment/analytics/usage, sau đó bật mạng lại.
5. Đối chiếu nhật ký request với usage API trả về; trường thiếu dữ liệu phải được hiển thị rõ.

## Minh chứng giao diện

Các ảnh sau dùng fixture trong test, không phải số liệu hay hóa đơn thật của tài khoản. Fixture đã được xóa sau test; dữ liệu gốc được giữ lại.

![Analytics offline bằng English, ER và khoảng trống biểu đồ](images/f789-analytics-fixture.png)

![Token và phí API tách khỏi ước tính, usage mới hiện ngay](images/f789-usage-fixture.png)

Bản debug: `app/build/outputs/apk/debug/app-debug.apk`. Kết quả kiểm tra lại trước push nằm trong `app/build/outputs/f789-push-*.log`; đây là log cục bộ, không chứa trong commit.
