-- I2. Suất chiếu buổi tối còn ghế (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;

SELECT m.title, r.name AS room_name, s.start_time, s.available_seats FROM showtime s
JOIN movies m ON s.movie_id= m.id
JOIN rooms r ON r.room_id= r.id
WHERE time(s.start_time) between '18:00:00' AND '23:59:59'
AND s.availavle_seats >=1 ORDER BY s.start_time ASC, r.name asc;