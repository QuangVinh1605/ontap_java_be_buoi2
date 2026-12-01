-- I3. Vé đã xác nhận của khách GOLD (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
SELECT b.booking_id, c.full_name, m.title, b.total_amount FROM bookings b
JOIN customers c ON b.user_id= c.id
JOIN movies m ON b.movie_id= m.id
WHERE b.status='CONFIRMED' AND c.member_level='GOLD'
GROUP BY total_amount DESC, booking_id ASC;