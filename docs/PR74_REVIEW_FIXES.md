# Sửa review PR #74 — 12/12/2026

Nhánh: `feature/72-weekly-insights-budget-failover`, HEAD trước sửa: `10dc197`.
Đã fetch origin, checkout main và fast-forward; main/origin/main vẫn `6daab40`. Sau đó quay về nhánh PR74. Không apply stash redesign, không merge PR.

Nguồn: https://github.com/kikimeomeo/social-ai-agent-nhom4/pull/74#pullrequestreview-6303051359

## Đối chiếu review

| Mục | Kết quả |
| --- | --- |
| 1. Cài mới báo connected giả khi không có accounts | `getAccounts()` bổ sung display rows cho platform thiếu: disconnected, 0 follower, tên kênh chung, không dùng danh tính mẫu. Không ghi account giả, bài đăng/bình luận/số liệu giả vào SQLite; số liệu thống kê tiếp tục đọc dữ liệu thật. Unit test DB rỗng và giữ nguyên account có sẵn. |
| 2. Tích hợp budget/failover toàn orchestrator | **Chờ PR73/#69 merge** theo issue và review. Sau fetch, ab517bb vẫn chỉ thuộc origin/fix/69-ux-navigation-f2-f3, không thuộc main. Không sửa AIAgentOrchestrator ở lượt này. |
| 3. Demo và token thu hồi sớm | Settings hiển thị nhãn Demo theo mode hiệu lực. Ngoài Demo, timestamp hết hạn hoặc account DB disconnected dù còn token đều báo đỏ. Page credential độc lập không bị gán expiry của OAuth user. |
| 4. Weekly provider request | OpenRouter dùng applyFreeRouting gồm max_price 0 và usage.include. Groq dùng max_completion_tokens và reasoning_effort low chỉ với model hỗ trợ. Test kiểm tra request body; không bật low cho llama thường. |
| 5. Token đang sửa và provider của Demo switch | Ghi lại baseline token sau callback lưu/refresh và ngắt kết nối, giữ draft người dùng mới nhập. Clear baseline khi view bị hủy. Tắt Demo chỉ kích hoạt provider đang chọn khi draft khớp cấu hình saved đã verify/catalog; draft chưa lưu giữ Demo và không bật provider cũ. |
| 6. UX budget | Tự tải cache miss bị chặn chỉ hiển thị inline. Dialog chỉ mở sau thao tác phân tích, khi fragment visible; có Cài đặt/Bật Demo/Hủy. 80% hiển thị vàng trước request; nút có trạng thái loading, restore sau success/error. |
| 7. Locale, trùng nội dung, lưu/confirm | Generator dùng resource context theo AppCompat locale/Activity configuration, không giữ Activity. Ẩn advice cũ, toast khi lưu budget, guard isAdded/binding cho reset/disconnect/callback. |

## Kiểm thử

- `testDebugUnitTest`: 109/109, 0 failures/errors/skipped.
- `assembleDebug`, `assembleDebugAndroidTest`, `lintDebug`: BUILD SUCCESSFUL. Lint còn 484 warnings, không có Error. Có diagnostic nội bộ quickfix TypographyEllipsis của lint với chuỗi cũ; task vẫn thành công.
- Gradle chạy qua ổ Q tạm cho đường dẫn Unicode; ánh xạ được gỡ trong finally.
- Lượt emulator trước: 29/29 passed. **Lượt cuối: 30/30 passed**, gồm test 80%/loading với HTTP giả. Emulator Pixel_8. Screenshot mới: artifacts/pr74-review/weekly.png và budget.png; log kiểm thử được lưu cùng thư mục (ignored).
- Test mới gồm provider selection khi tắt Demo; nhãn Demo/revoked/expired cả FB/Threads; draft sau lưu/ngắt; wrapped locale; budget inline vs explicit dialog và chuyển Demo; warning/loading trước fake response.
- Fixture mới khôi phục preferences, cache và account DB; usage fixture xóa bằng request_id. Không dùng key thật để gọi LLM trong bộ test mới.
- `git diff --check` pass. DatabaseHelper và AIAgentOrchestrator không thay đổi so với HEAD trong lượt sửa review.

## Trạng thái bàn giao

Người dùng đã yêu cầu commit/push các thay đổi review và đăng comment kết quả lên PR74 sau nghiệm thu. PR74 vẫn draft. Chưa đủ điều kiện nghiệm thu toàn bộ issue #72 vì mục 2 còn phụ thuộc #73; cần rebase và tích hợp, chạy lại unit/build/instrumentation sau đó.
