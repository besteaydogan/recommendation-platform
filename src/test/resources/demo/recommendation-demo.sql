INSERT INTO products (product_id, category_id) VALUES
    ('book-01', 'books'),
    ('book-02', 'books'),
    ('book-03', 'books'),
    ('book-04', 'books'),
    ('book-05', 'books'),
    ('keyboard-01', 'electronics');

INSERT INTO orders (order_id, user_id) VALUES
    (1, 'demo-buyer-1'),
    (2, 'demo-buyer-2'),
    (3, 'demo-buyer-3'),
    (4, 'demo-buyer-4');

INSERT INTO order_items (order_id, product_id, quantity) VALUES
    (1, 'book-01', 1),
    (1, 'book-02', 1),
    (1, 'book-03', 1),
    (1, 'book-04', 1),
    (1, 'book-05', 1),
    (2, 'book-02', 1),
    (2, 'book-05', 1),
    (3, 'book-05', 1),
    (1, 'keyboard-01', 1),
    (2, 'keyboard-01', 1),
    (3, 'keyboard-01', 1),
    (4, 'keyboard-01', 1);
